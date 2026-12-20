# or-agent (Android app name: OpenRouter)

OpenRouter対応のAndroidクライアント。モデル選択・スキル（`SKILL.md` + Tool Callingループ）・全チャット共通Memory・画像入力（Vision）・Android共有（リンク／Galaxyスクリーンショット等）・端末位置情報スキル・Google Calendar / Drive連携・Web/X検索・SQLite永続化をRust（`crates/or-core`）で実装し、UniFFI経由でJetpack Compose（`android/`）から呼び出す構成です。

UIは日本語 / English とライト / ダークテーマの切替、チャット上のMarkdownレンダリング（見出し・コードブロック・GFMテーブル・リンク等）に対応しています。

## 主な機能

- **モデル選択**: OpenRouterのモデルカタログ取得・キャッシュ、発表日（新着）順ソート、半角/全角スペース区切りの単語部分一致検索、`★ピン留め` / `Tools` / `Reasoning` / `Vision` フィルタ、スキル互換性診断
- **画像入力（Vision）＆ Android Share連携**:
  - 入力欄の Photo Picker から最大4枚の画像を添付可能（自動EXIF回転・HEIC対応・最大1536px圧縮）
  - ブラウザからのURL共有（`text/plain`）に加え、Galaxyのスクリーンショット直後の共有バーやギャラリーからの単一／複数画像共有（`image/*`）に対応
- **全チャット共通 Memory**: 会話を跨いで自動注入されるユーザー記憶（SQLite永続化・シークレット自動拒否）。チャット上の `memory_save` / `memory_delete` とドロワーの「Memory」管理シートの双方で編集可能
- **スキル＆端末位置情報**:
  - 同梱スキル: `web-research`（Web検索 + `web_fetch` + `current_time`）、`android-location`（承認付き端末位置情報＋逆ジオコーディング）
  - テンプレート: `google-workspace-calendar`、`google-workspace-drive`（ローカルループバック OAuth 2.0 PKCE + Android Keystore暗号化保存）
  - チャットからの `skill_catalog` / `skill_install` により、ユーザー承認後そのまま同一ターン内で新スキルを実行可能
- **Web検索 ＆ X検索**: OpenRouterの `openrouter:web_search`（`Auto` / `Exa` / `Native` / `Perplexity` + xAI/Grok向け `x_search` トグル）と追加料金なしのローカルDuckDuckGo検索
- **セキュリティ対策**: Google OAuthホスト制限（`*.googleapis.com` + HTTPS必須）、SSRF防御（静的＋DNS＋リダイレクト検査）、応答サイズ上限、危険URLスキーム遮断、`network_security_config` / `data_extraction_rules`

## ディレクトリ構成

- `crates/or-core/`: ドメインモデル、OpenRouter SSE通信、OAuth 2.0 PKCE管理、セキュリティ検証、Memory・スキル実行ループ、SQLite永続化、UniFFI公開境界
- `crates/uniffi-bindgen/`: Kotlinバインディング生成CLI（グローバル導入不要）
- `skills/`: 同梱スキルと追加用テンプレート（`skills/templates/`）
- `android/`: Jetpack Compose Androidアプリ（Keystore暗号化・LocationManagerブリッジ・純Kotlin Markdownパーサ）
- `scripts/build-rust-android.sh`: Android向け `.so` クロスビルド + Kotlinバインディング生成スクリプト
- `docs/architecture.md`: アーキテクチャ設計書

## ビルド・テスト手順

1. Rustコアのテスト実行
   ```bash
   cargo test
   ```

2. Android向けネイティブライブラリ (`libor_core.so`) と UniFFI Kotlinコードの生成
   ```bash
   ./scripts/build-rust-android.sh arm64-v8a x86_64
   ```

3. Android単体テスト・APKビルド・実機インストール
   ```bash
   gradle -p android testDebugUnitTest assembleDebug
   adb install -r android/app/build/outputs/apk/debug/app-debug.apk
   ```
