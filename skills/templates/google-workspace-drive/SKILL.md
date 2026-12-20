---
id: google-workspace-drive
name: Google Drive (Google Workspace)
description: Google Drive API でファイル・ドキュメント・スプレッドシートの検索やテキスト書き出しを行います
name_en: Google Drive (Google Workspace)
description_en: Search Google Drive files and export Google Docs and Sheets as text using the Drive API.
tools:
  - name: gdrive_search_files
    description: 'Google Drive内のファイルを検索します (例: name contains "議事録" and trashed = false)'
    parameters_json_schema: |
      {
        "type": "object",
        "properties": {
          "q": {"type": "string", "description": "Drive検索クエリ"},
          "pageSize": {"type": "integer", "description": "最大取得件数（既定 15）"},
          "fields": {"type": "string", "description": "取得フィールド (例: files(id,name,mimeType,modifiedTime,webViewLink))"}
        },
        "required": ["q"]
      }
    approval: AlwaysAllow
    kind:
      type: http_endpoint
      config:
        method: Get
        url_template: https://www.googleapis.com/drive/v3/files
        auth:
          type: google_oauth
          scopes:
            - https://www.googleapis.com/auth/drive.readonly
  - name: gdrive_export_google_doc
    description: Googleドキュメントやスプレッドシートを指定MIMEタイプ (text/plain や text/csv) でエクスポートして読み取ります
    parameters_json_schema: |
      {
        "type": "object",
        "properties": {
          "fileId": {"type": "string", "description": "DriveのファイルID"},
          "mimeType": {"type": "string", "description": "出力形式 (例: text/plain, text/csv)"}
        },
        "required": ["fileId", "mimeType"]
      }
    approval: AlwaysAllow
    kind:
      type: http_endpoint
      config:
        method: Get
        url_template: https://www.googleapis.com/drive/v3/files/{fileId}/export
        auth:
          type: google_oauth
          scopes:
            - https://www.googleapis.com/auth/drive.readonly
---
Google Drive API v3 を操作するスキルです。

- ファイル検索時はデフォルトで `trashed = false` を条件に含め、`fields` に `"files(id,name,mimeType,modifiedTime,webViewLink)"` を指定してください。
- Googleドキュメント（`application/vnd.google-apps.document`）やスプレッドシート（`application/vnd.google-apps.spreadsheet`）の本文を読む場合は `gdrive_export_google_doc`（`mimeType: "text/plain"` または `"text/csv"`）を使用してください。
- Google OAuth 未連携エラーが返った場合は、左上のメニュー →「Google Workspace 連携」からサインインするよう案内してください（Google Cloud 側は **デスクトップ アプリ** 型の OAuth クライアントを使用します）。
