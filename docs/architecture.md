# Architecture: `or-agent`

## Problem

OpenRouterの300種以上のモデルを切り替えながら、`SKILL.md`形式のシステム指示とTool Calling（関数呼び出しループ）を組み合わせて実行できるAndroidアプリをRust中心で構築する。単純にOpenRouterのHTTPクライアントをFFIで公開すると、SSEチャンクの再構築、ツール引数の断片結合、モデル機能（`tools`や`reasoning`対応有無）と有効スキルの整合性チェック、キャンセル制御がKotlin側とRust側に分散する。さらにAndroid環境では、(1) `cdylib`内に`#[tokio::main]`が存在しない、(2) APIキーはSQLiteではなくAndroid Keystore側に置く必要がある、(3) SSEのトークン更新（毎秒数十回）で会話履歴全体をFFI越しに毎回シリアライズするとComposeの再描画負荷になる、という境界条件がある。

## Usage (caller's view)

### Kotlin (Jetpack Compose ViewModel)

Kotlin側は単一の`OrEngine`インスタンスだけを保持し、OpenRouterのJSON形式やSSEプロトコル、ツール実行ループを意識しない。

```kotlin
class ChatViewModel(
    appContext: Context,
    secretStore: KeystoreSecretStore,
    hostTools: AndroidHostToolExecutor,
) : ViewModel() {
    private val engine = OrEngine(
        EngineConfig(
            dbPath = appContext.getDatabasePath("or_agent.db").absolutePath,
            baseUrl = null,
            appReferer = "https://github.com/local/or-agent",
            appTitle = "OR Agent",
            defaultMaxToolRounds = 6u,
            toolFallbackPolicy = ToolFallbackPolicy.PROMPT_ONLY_WITH_WARNING,
        ),
        secretStore = secretStore,
        hostTools = hostTools,
    )

    private var activeTurn: ActiveTurn? = null

    fun onSelectModel(conversationId: String, modelId: String) {
        viewModelScope.launch {
            // モデル変更時に、現在有効なスキルとの互換性警告も一括で返る
            val detail = engine.setConversationModel(conversationId, modelId)
            _uiState.update { it.copy(conversation = detail) }
        }
    }

    fun onToggleSkill(conversationId: String, skillId: String, enabled: Boolean) {
        viewModelScope.launch {
            val detail = engine.setSkillEnabled(conversationId, skillId, enabled)
            _uiState.update { it.copy(conversation = detail) }
        }
    }

    fun onSendMessage(conversationId: String, prompt: String) {
        activeTurn?.cancel()
        activeTurn = engine.startTurn(
            conversationId = conversationId,
            userPrompt = prompt,
            observer = object : TurnObserver {
                override fun onEvent(event: TurnEvent) {
                    when (event) {
                        is TurnEvent.TextDelta -> appendStreamingText(event.delta)
                        is TurnEvent.ReasoningDelta -> appendStreamingReasoning(event.delta)
                        is TurnEvent.ToolCallStarted -> markToolRunning(event.callId, event.toolName, event.argumentsJson)
                        is TurnEvent.ToolApprovalNeeded -> promptUserApproval(event.request)
                        is TurnEvent.ToolCallFinished -> markToolResult(event.record)
                        is TurnEvent.TurnCompleted -> finishTurn(event.assistantMessage, event.usage)
                        is TurnEvent.TurnCancelled -> clearStreamingState()
                        is TurnEvent.TurnFailed -> showTurnError(event.error)
                    }
                }
            },
        )
    }

    fun onApproveTool(callId: String, approved: Boolean) {
        activeTurn?.resolveApproval(
            callId = callId,
            decision = if (approved) ApprovalDecision.ALLOW_ONCE else ApprovalDecision.DENY,
        )
    }

    override fun onCleared() {
        activeTurn?.cancel()
        engine.close()
    }
}
```

### Rust (Integration test / headless CLI)

Androidエミュレータを起動せず、`cargo test`だけでモデル互換性判定・`SKILL.md`パース・ツールループ全体を検証できる。

```rust
let engine = OrEngine::new(
    EngineConfig::in_memory(),
    Arc::new(MemorySecretStore::with_key("sk-or-v1-test")),
    Arc::new(NoopHostToolExecutor),
)?;

let skill = engine.import_skill_markdown(include_str!("../../skills/web-research/SKILL.md"))?;
let conv = engine.create_conversation(Some("anthropic/claude-sonnet-4.5".into()), vec![skill.id])?;
assert!(conv.compatibility_issues.is_empty());
```

## Shape

公開境界は`crates/or-core`単一クレートに集約し、補助クレートはKotlinバインディング生成用の`crates/uniffi-bindgen`のみとする（`per laziness-protocol`, `per minimize-reader-load`）。`or-core`と別にパススルー用の`or-ffi`クレートを作らない。

```text
or-agent/
├── Cargo.toml
├── crates/
│   ├── or-core/
│   │   └── src/
│   │       ├── lib.rs              # UniFFI公開ファサード (OrEngine, ActiveTurn)
│   │       ├── error.rs            # ドメインエラーとFFIエラー変換
│   │       ├── domain/
│   │       │   ├── mod.rs
│   │       │   ├── model.rs        # ModelSpec, ModelCapabilities, ModelFilter, 互換性判定
│   │       │   ├── skill.rs        # Skill, SKILL.mdパーサ, ModelHint
│   │       │   ├── tool.rs         # ToolSpec, ToolKind (Builtin / Http / Host), ApprovalPolicy
│   │       │   └── conversation.rs # Conversation, Message, ToolCallRecord, TurnEvent
│   │       ├── agent/
│   │       │   ├── mod.rs
│   │       │   ├── runner.rs       # SSEストリーム結合 + マルチステップToolループ制御
│   │       │   └── executor.rs     # 組み込みツール・宣言的HTTPツール・Hostブリッジ実行
│   │       ├── openrouter/
│   │       │   └── mod.rs          # 非公開Wire DTO, /models取得, /chat/completions SSE
│   │       └── storage/
│   │           └── mod.rs          # SQLite永続化 (モデルキャッシュ, スキル, 会話履歴)
│   └── uniffi-bindgen/
│       └── src/main.rs             # グローバル導入不要のKotlinバインディング生成器
├── skills/                         # 同梱デフォルトスキル (SKILL.md)
├── scripts/
│   └── build-rust-android.sh       # Nix SDK自動検出 + cargo-ndk + Kotlinコード生成
└── android/                        # Jetpack Compose アプリ (Kotlin)
```

主要な設計判断は以下の通り。

1. **単一ファサードによる深いインターフェース (`OrEngine`)**:
   OpenRouterのWire型（`WireChatRequest`, `WireSseDelta`）、内部のマルチスレッド`tokio::Runtime`、SQLiteのスキーマはすべて`pub(crate)`以下に隠蔽する（`per boundary-discipline`）。Kotlinに公開するのは`OrEngine`、`ActiveTurn`、および2つのForeign Trait（`SecretStore`, `HostToolExecutor`）に限定する。
2. **低頻度スナップショットと高頻度ストリームの分離 (`per separate-before-serializing-shared-state`)**:
   モデル一覧（300件超）や会話設定の更新は`ConversationDetail`スナップショットとして返し、生成中のトークン差分・推論（Reasoning）差分・ツール発火状態はターン専用の`ActiveTurn` + `TurnObserver`ストリームで流す。1ターンにつき1つの独立したTokioタスクが状態を持ち、キャンセル用の`CancellationToken`とツール承認待ち用の`Mutex<HashMap<String, oneshot::Sender<ApprovalDecision>>>`だけを`ActiveTurn`が共有する。
3. **モデル機能とスキル要件の整合性を型で表現 (`per type-system-discipline`)**:
   `Skill`はシステムプロンプト本文だけでなく、束ねる`Vec<ToolBinding>`と推奨モデル条件（`ModelHint`）を持つ。`check_compatibility(&ModelSpec, &[Skill]) -> Vec<CompatibilityIssue>`純粋関数により、`supported_parameters`に`"tools"`を持たないモデルでツール付きスキルを有効化した場合は`CompatibilityIssue::ModelLacksToolSupport`を即座に返す。実行時にはツール定義の送信を安全に抑止するか、明示エラーにするかをポリシーで制御でき、サイレントなAPI 400エラーを防ぐ。
4. **Web検索と3種類のツール実行経路を単一の`ToolKind` + 会話設定に統合 (`per model-the-domain`)**:
   - **OpenRouter Server Tool (`openrouter:web_search`)**: 会話ごとのWeb検索トグル（`WebSearchMode::OpenRouterServer`、エンジン `Auto` / `Native` / `Exa` / `Perplexity` / `Parallel` 選択可）またはスキル側の宣言で有効化できる。非推奨となった旧 `plugins: [{ id: "web" }]` ではなく最新の `tools: [{ "type": "openrouter:web_search" }]` Server Tool 仕様を使用し、レスポンスの `annotations`（`url_citation`）を `UrlCitation` として抽出・UI表示する。OpenRouter側で実行されるため、クライアントTool Calling非対応のモデルでも動作する。
   - **`Builtin` (Rust純粋実装)**: `WebSearch`（DuckDuckGo HTML検索による追加課金なしのローカル実行モード `WebSearchMode::ClientDuckDuckGo` でも利用）、`WebFetch`（URL本文抽出）、`CurrentTime`。
   - **`HttpEndpoint`**: `SKILL.md`フロントマターで宣言できるカスタムHTTP/Webhookツール（URLテンプレート、メソッド、JSON Schema引数）。
   - **`HostBridge`**: `HostToolExecutor`トレイト経由でAndroid側に委譲するツール（クリップボード参照・書き込みなど）。
   すべてのクライアント実行ツールは`ApprovalPolicy`（`AlwaysAllow` / `ConfirmEachTime`）を持ち、副作用のあるツール実行前にUI確認を挟める。また`max_tool_rounds`上限により無限ループによるOpenRouterクレジット消費を構造的に防ぐ。
5. **機密情報の非永続化境界とOAuth 2.0 (PKCE)**:
   OpenRouterのAPIキー、Google Workspace OAuthトークン（`access_token` / `refresh_token`）、名前付きBearerトークンはSQLiteに一切保存せず、汎用 `SecretStore` トレイト経由でAndroid Keystore（`EncryptedSharedPreferences`）に暗号化保存する。Google OAuth 2.0はRustコア内のローカルループバック（`127.0.0.1:<port>` + PKCE `S256`）で認可コードを受け取り、有効期限切れ時は `HttpEndpoint` 実行直前に自動リフレッシュする。
6. **チャットからのスキル自己管理とGoogle Calendarの2経路対応**:
   - エージェントには組み込みメタツール（`skill_catalog`, `skill_install`, `skill_set_enabled`）を公開する。`skill_install` はYAML/JSON Schemaを事前検証した上で必ずユーザー確認（`ConfirmEachTime` + スキル要約プレビュー）を要求し、承認後は同一ターンの次ラウンドから新スキルのツールを動的に有効化する。
   - Googleカレンダーは、(a) OAuth設定不要で端末同期済みカレンダーを即座に読み書きできる Android `CalendarContract` ブリッジ（`google-calendar-android`）と、(b) Gmail・Drive・Tasksと同様にOAuth 2.0 Bearerトークンで直接REST APIを叩く `HttpEndpoint`（`google-workspace-*`）の両方を提供する。

## Synthesis decision

以下の2つの構造案を比較し、統合した。

- **候補A（機能別サービス分割: `ModelService` + `SkillService` + `ChatService`）**:
  ターン単位の`ActiveTurn`ハンドルと`TurnObserver`による差分通知は軽量で優れていたが、モデル選択とスキル有効化の整合性判定をKotlin ViewModel側で複数サービスを跨いで調整する必要があり、モジュールが浅くなる問題があった。
- **候補B（単一Reduxストア: `dispatch(AppAction)` -> `onState(AppState)`）**:
  状態の単一情報源化と互換性判定の一元化に優れていたが、SSEの1トークンごとにモデル一覧や全会話履歴を含む`AppState`全体をFFI越しに複製する負荷が大きかった。
- **採用構成**:
  候補Bの「単一エンジンによるドメイン状態と互換性判定の一元所有（`OrEngine`）」をベースにしつつ、生成中の高頻度イベントのみ候補Aの「ターン限定ハンドル（`ActiveTurn` + `TurnObserver`）」を移植した。`or-ffi`別クレート案はパススルー関数が増えるだけのため却下した。

## Tradeoffs accepted

- 100% Pure Rust GUI（Slint / Dioxus）ではなくJetpack Composeを採用する代わりに、KotlinとRust間のUniFFIバインディング生成ステップを受け入れる。これによりAndroid標準の日本語IME入力、バックグラウンド制御、Keystore連携の安定性を優先する。
- 全状態を単一の`StateFlow<AppState>`で毎トークン丸ごと同期する単純さを手放す代わりに、ストリーミング中のみ`TurnEvent`差分イベントを扱う。これによりFFIコピー量とComposeの不要な再コンポーズを抑える。
- OpenSSLではなく`rustls`と`rusqlite (bundled)`を採用し、バイナリサイズが数MB増える代わりに、Nix + `cargo-ndk`環境でのC系クロスコンパイル依存トラブルをゼロにする。

## Alternatives considered

- **Pure Rust UI (`Dioxus Mobile` / `Slint` / `egui` + `android-activity`)**: 単一言語で完結するが、Android上での日本語変換（IME予測候補ウィンドウ位置やクリップボード連携）、アクセシビリティ、Keystore統合でOS標準挙動との乖離が出やすいため不採用とした。
- **Tauri v2 Mobile**: Webフロントエンド資産を流用できるが、チャットUIとRustコアの間にWebView IPCが入り、ネイティブComposeに比べて起動速度・メモリ効率・リストスクロール体験が劣るため不採用とした。
- **OpenRouterのレスポンスJSONをそのままKotlinへ渡す薄いHTTPラッパー**: Rust側のコード量は最小になるが、SSEの断片化された`tool_calls[i].function.arguments`の再構築やツール実行ループがKotlinへ漏出し、Rustでコアロジックを書く意味が失われるため不採用とした。

## Open questions and risks

1. **ツール未対応モデル選択時の挙動**: ツールを持つスキルが有効な状態で、Tool Calling非対応モデルを選んだ場合、「警告バナーを出した上でシステムプロンプト部分だけ適用して送信可能にする」か、「モデル変更またはスキル解除まで送信をブロックする」か？（初期設計では警告を出しつつプロンプト指示のみ適用するフォールバックを既定値としている）
2. **マルチモーダル入力（画像添付）の優先度**: `ModelCapabilities.supports_vision`は初期型に含めているが、画像添付（カメラ/ギャラリーからのBase64またはURI渡し）を初期フェーズから実装対象に含めるか、まずはテキスト + スキル（Tool Calling）の完成を優先するか？
3. **カスタムスキルの配布・取り込み形式**: 単一ファイルの`SKILL.md`インポートだけで十分か、複数ファイルを含むディレクトリ/ZIP（OpenCode互換スキルディレクトリ）のインポートもサポートするか？

## Next implementation step

`crates/or-core/src/domain/skill.rs`の`SKILL.md`パーサと`storage`のSQLiteスキーマ初期化から実装を開始し、次に`openrouter`の`/api/v1/models`取得・キャッシュとSSE + Tool Callingループ（`agent/runner.rs`）を単体テスト付きで埋める。
