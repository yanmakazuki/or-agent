# or-agent (Android app name: OpenRouter)

OpenRouter対応のAndroidクライアント。モデル選択・スキル（`SKILL.md` + Tool Callingループ）・チャットからの動的スキル追加・Google Calendar / Google Workspace連携・Web検索・SQLite永続化をRust（`crates/or-core`）で実装し、UniFFI経由でJetpack Compose（`android/`）から呼び出す構成です。

UIは日本語 / English の切替（初期値はシステム言語追従）と、システム / ライト / ダークテーマの切替に対応しています。

## 主な機能

- **モデル選択**: OpenRouterのモデルカタログ取得・キャッシュ、キーワード検索、`★ピン留め` / `Tools対応` / `Reasoning` / `Vision` フィルタ、スキル要件との互換性診断
- **チャットからのスキル導入・自己管理**:
  - チャット上で「Googleカレンダーのスキルをインストールして今週の予定を教えて」のように指示すると、エージェントが `skill_catalog` / `skill_install` メタツールを呼び出し、ユーザー確認ダイアログでの承認後、**同一ターン内でそのまま新しいスキルのツールを実行**できます
- **Google Calendar / Google Workspace 2経路対応**:
  1. **端末同期カレンダー (`google-calendar-android`)**: OAuth設定不要。Androidの `CalendarContract` 経由で端末に同期済みのGoogleカレンダーの予定取得・追加・削除を実行します
  2. **Google Workspace REST API (`google-workspace-calendar`, `gmail`, `drive`, `tasks`)**: Rustコア内蔵のローカルループバック OAuth 2.0 (PKCE `S256`) 認可と `refresh_token` 自動更新により、Google APIを直接呼び出します（トークンはAndroid Keystoreで暗号化保存）
- **Web検索**: OpenRouterの `openrouter:web_search` Server Tool（`Auto` / `Exa` / `Native` / `Perplexity`）と、追加料金なしのローカルDuckDuckGo検索を切り替え可能

## ディレクトリ構成

- `crates/or-core/`: ドメインモデル、OpenRouter SSE通信、OAuth 2.0 PKCE管理、スキル自己管理・実行ループ、SQLite永続化、UniFFI公開境界
- `crates/uniffi-bindgen/`: Kotlinバインディング生成CLI（グローバル導入不要）
- `skills/`: 同梱デフォルトスキルと追加用テンプレート（`skills/templates/`）
- `android/`: Jetpack Compose Androidアプリ（Keystore暗号化・`CalendarContract`・ランタイム権限ブリッジ含む）
- `scripts/build-rust-android.sh`: Android向け `.so` クロスビルド + Kotlinバインディング生成スクリプト
- `docs/architecture.md`: アーキテクチャ設計書

## ビルド手順

1. Rustコアのテスト実行
   ```bash
   cargo test
   ```

2. Android向けネイティブライブラリ (`libor_core.so`) と UniFFI Kotlinコードの生成
   ```bash
   ./scripts/build-rust-android.sh arm64-v8a x86_64
   ```

3. Android APKのビルド・実機インストール
   ```bash
   gradle -p android assembleDebug
   adb install -r android/app/build/outputs/apk/debug/app-debug.apk
   ```
