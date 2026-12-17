# or-agent (Android app name: OpenRouter)

OpenRouter対応のAndroidクライアント。モデル選択・スキル（`SKILL.md` + Tool Callingループ）・Web検索・SQLite永続化をRust（`crates/or-core`）で実装し、UniFFI経由でJetpack Compose（`android/`）から呼び出す構成です。

UIは日本語 / English の切替（初期値はシステム言語追従）と、システム / ライト / ダークテーマの切替に対応しています（ナビゲーションドロワーの「設定」から変更可能）。

## ディレクトリ構成

- `crates/or-core/`: ドメインモデル、OpenRouter通信、スキル実行ループ、SQLite永続化、UniFFI公開境界
- `crates/uniffi-bindgen/`: Kotlinバインディング生成CLI（グローバル導入不要）
- `skills/`: 同梱サンプルスキル（`SKILL.md`）
- `android/`: Jetpack Compose Androidアプリ
- `scripts/build-rust-android.sh`: Android向け `.so` クロスビルド + Kotlinバインディング生成スクリプト
- `docs/architecture.md`: アーキテクチャ設計書

## ビルド手順

1. Rustコアのテスト実行
   ```bash
   cargo test
   ```

2. Android向けネイティブライブラリ (`libor_core.so`) と UniFFI Kotlinコードの生成
   ```bash
   ./scripts/build-rust-android.sh arm64-v8a
   ```
   エミュレータ（x86_64）も含める場合:
   ```bash
   ./scripts/build-rust-android.sh arm64-v8a x86_64
   ```

3. Android APKのビルド
   ```bash
   gradle -p android assembleDebug
   ```
