---
id: google-workspace-calendar
name: Google Calendar API (OAuth)
description: Google Calendar REST API v3 を直接呼び出して予定の検索・作成・更新・削除を行います
name_en: Google Calendar API (OAuth)
description_en: List, create, and delete events on Google Calendar through the Google Calendar REST API v3.
tools:
  - name: gcal_api_list_events
    description: Googleプライマリカレンダーの予定をREST APIで取得します
    parameters_json_schema: |
      {
        "type": "object",
        "properties": {
          "timeMin": {"type": "string", "description": "RFC3339 開始時刻 (例: 2026-12-18T00:00:00Z)"},
          "timeMax": {"type": "string", "description": "RFC3339 終了時刻 (例: 2026-12-25T23:59:59Z)"},
          "singleEvents": {"type": "boolean", "description": "繰り返し予定を展開する場合はtrue"},
          "orderBy": {"type": "string", "description": "singleEvents=true の場合は startTime"},
          "q": {"type": "string", "description": "検索キーワード（任意）"},
          "maxResults": {"type": "integer", "description": "最大件数（既定 20）"}
        },
        "required": ["timeMin"]
      }
    approval: AlwaysAllow
    kind:
      type: http_endpoint
      config:
        method: Get
        url_template: https://www.googleapis.com/calendar/v3/calendars/primary/events
        auth:
          type: google_oauth
          scopes:
            - https://www.googleapis.com/auth/calendar.readonly
  - name: gcal_api_create_event
    description: Googleプライマリカレンダーに予定を作成します
    parameters_json_schema: |
      {
        "type": "object",
        "properties": {
          "summary": {"type": "string", "description": "予定タイトル"},
          "description": {"type": "string", "description": "説明（任意）"},
          "location": {"type": "string", "description": "場所（任意）"},
          "start": {
            "type": "object",
            "properties": {"dateTime": {"type": "string"}, "timeZone": {"type": "string"}},
            "required": ["dateTime"]
          },
          "end": {
            "type": "object",
            "properties": {"dateTime": {"type": "string"}, "timeZone": {"type": "string"}},
            "required": ["dateTime"]
          }
        },
        "required": ["summary", "start", "end"]
      }
    approval: ConfirmEachTime
    kind:
      type: http_endpoint
      config:
        method: Post
        url_template: https://www.googleapis.com/calendar/v3/calendars/primary/events
        auth:
          type: google_oauth
          scopes:
            - https://www.googleapis.com/auth/calendar.events
  - name: gcal_api_delete_event
    description: Googleプライマリカレンダーの指定イベントIDを削除します
    parameters_json_schema: |
      {
        "type": "object",
        "properties": {
          "eventId": {"type": "string", "description": "イベントID"}
        },
        "required": ["eventId"]
      }
    approval: ConfirmEachTime
    kind:
      type: http_endpoint
      config:
        method: Delete
        url_template: https://www.googleapis.com/calendar/v3/calendars/primary/events/{eventId}
        auth:
          type: google_oauth
          scopes:
            - https://www.googleapis.com/auth/calendar.events
---
Google Calendar API v3 を操作するスキルです。

- 相対日時（「今日」「明日」「来週」等）を扱う場合は、現在日時とタイムゾーンオフセット（例: `+09:00`）を正確に確認してから RFC3339 形式で `timeMin` / `timeMax` / `start.dateTime` / `end.dateTime` を指定してください。
- 予定一覧取得時は必ず `singleEvents: true`, `orderBy: "startTime"` を指定してください。
- 新規登録の前に対象日の既存予定を `gcal_api_list_events` で確認し、重複登録を防いでください。
- Google OAuth 未連携エラーが返った場合は、左上のメニュー →「Google Workspace 連携」からサインインするよう案内してください（Google Cloud でクライアントを作成する際は、ローカルループバック PKCE を使うため **デスクトップ アプリ** 型を選択してください）。
