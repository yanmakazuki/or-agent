---
id: google-calendar-android
name: Googleカレンダー (端末同期)
description: Android端末に同期済みのGoogleカレンダーの予定一覧取得・予定追加・削除を行います（OAuth設定不要）
tools:
  - name: calendar_list_calendars
    description: 端末に同期されているカレンダー一覧（Googleアカウント等）を取得します
    parameters_json_schema: |
      {"type":"object","properties":{}}
    approval: AlwaysAllow
    kind:
      type: host_bridge
      capability: calendar.list_calendars
  - name: calendar_list_events
    description: 指定した日時範囲のカレンダー予定一覧を取得します（繰り返し予定も展開されます）
    parameters_json_schema: |
      {
        "type": "object",
        "properties": {
          "start_iso": {"type": "string", "description": "開始日時 (ISO 8601 例: 2026-12-18T00:00:00+09:00)"},
          "end_iso": {"type": "string", "description": "終了日時 (ISO 8601 例: 2026-12-25T23:59:59+09:00)"},
          "query": {"type": "string", "description": "タイトル・説明の部分一致フィルタ（任意）"},
          "calendar_id": {"type": "integer", "description": "対象カレンダーID（省略時は全表示カレンダー）"},
          "max_results": {"type": "integer", "description": "最大取得件数（既定 30）"}
        },
        "required": ["start_iso", "end_iso"]
      }
    approval: AlwaysAllow
    kind:
      type: host_bridge
      capability: calendar.list_events
  - name: calendar_create_event
    description: カレンダーに新しい予定を追加します
    parameters_json_schema: |
      {
        "type": "object",
        "properties": {
          "title": {"type": "string", "description": "予定のタイトル"},
          "start_iso": {"type": "string", "description": "開始日時 (ISO 8601 例: 2026-12-19T10:00:00+09:00)"},
          "end_iso": {"type": "string", "description": "終了日時 (ISO 8601 例: 2026-12-19T11:00:00+09:00)"},
          "description": {"type": "string", "description": "予定メモ・詳細（任意）"},
          "location": {"type": "string", "description": "場所（任意）"},
          "calendar_id": {"type": "integer", "description": "追加先カレンダーID（省略時はメインのGoogleカレンダー）"},
          "all_day": {"type": "boolean", "description": "終日予定にする場合はtrue"}
        },
        "required": ["title", "start_iso", "end_iso"]
      }
    approval: ConfirmEachTime
    kind:
      type: host_bridge
      capability: calendar.create_event
  - name: calendar_delete_event
    description: 指定したevent_idの予定を削除します
    parameters_json_schema: |
      {
        "type": "object",
        "properties": {
          "event_id": {"type": "integer", "description": "削除対象のevent_id"}
        },
        "required": ["event_id"]
      }
    approval: ConfirmEachTime
    kind:
      type: host_bridge
      capability: calendar.delete_event
---
ユーザーのスケジュール確認・空き時間検索・予定登録を行う際は、まず現在日時を確認した上で ISO 8601 形式（タイムゾーンオフセット付き）で `calendar_list_events` や `calendar_create_event` を呼び出してください。
予定の作成や削除の前には日時とタイトルを正確に揃え、重複予定がないか事前に `calendar_list_events` で確認してください。
