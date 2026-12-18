---
id: google-workspace-gmail
name: Gmail (Google Workspace)
description: Gmail API でメール検索・本文確認・下書き作成を行います
tools:
  - name: gmail_search_messages
    description: 'Gmailの検索クエリ (例: is:unread, from:example.com) でメッセージID一覧を取得します'
    parameters_json_schema: |
      {
        "type": "object",
        "properties": {
          "q": {"type": "string", "description": "Gmail検索クエリ"},
          "maxResults": {"type": "integer", "description": "最大取得件数（既定 10）"}
        },
        "required": ["q"]
      }
    approval: AlwaysAllow
    kind:
      type: http_endpoint
      config:
        method: Get
        url_template: https://gmail.googleapis.com/gmail/v1/users/me/messages
        auth:
          type: google_oauth
          scopes:
            - https://www.googleapis.com/auth/gmail.readonly
  - name: gmail_get_message
    description: メッセージIDを指定してGmailの件名・送信者・スニペット・本文構造を取得します
    parameters_json_schema: |
      {
        "type": "object",
        "properties": {
          "id": {"type": "string", "description": "GmailメッセージID"},
          "format": {"type": "string", "description": "full または metadata（既定 full）"}
        },
        "required": ["id"]
      }
    approval: AlwaysAllow
    kind:
      type: http_endpoint
      config:
        method: Get
        url_template: https://gmail.googleapis.com/gmail/v1/users/me/messages/{id}
        auth:
          type: google_oauth
          scopes:
            - https://www.googleapis.com/auth/gmail.readonly
---
Gmailのメールを探す際はまず `gmail_search_messages` で対象メッセージIDを絞り込み、必要なIDに対して `gmail_get_message` を呼び出してください。
Google OAuth 未連携の場合は、ドロワーの「Google Workspace 連携」からサインインするよう案内してください。
