---
id: google-workspace-tasks
name: Google Tasks (Google Workspace)
description: Google Tasks API でToDoタスクの一覧取得・新規追加・完了更新を行います
tools:
  - name: gtasks_list
    description: デフォルトタスクリストのタスク一覧を取得します
    parameters_json_schema: |
      {
        "type": "object",
        "properties": {
          "showCompleted": {"type": "boolean", "description": "完了済みタスクも含めるか"},
          "maxResults": {"type": "integer", "description": "最大取得件数（既定 30）"}
        }
      }
    approval: AlwaysAllow
    kind:
      type: http_endpoint
      config:
        method: Get
        url_template: https://tasks.googleapis.com/tasks/v1/lists/@default/tasks
        auth:
          type: google_oauth
          scopes:
            - https://www.googleapis.com/auth/tasks.readonly
  - name: gtasks_create
    description: デフォルトタスクリストに新しいタスクを追加します
    parameters_json_schema: |
      {
        "type": "object",
        "properties": {
          "title": {"type": "string", "description": "タスクのタイトル"},
          "notes": {"type": "string", "description": "メモ・詳細（任意）"},
          "due": {"type": "string", "description": "期限日時 RFC3339 (例: 2026-12-20T00:00:00.000Z)"}
        },
        "required": ["title"]
      }
    approval: ConfirmEachTime
    kind:
      type: http_endpoint
      config:
        method: Post
        url_template: https://tasks.googleapis.com/tasks/v1/lists/@default/tasks
        auth:
          type: google_oauth
          scopes:
            - https://www.googleapis.com/auth/tasks
  - name: gtasks_patch
    description: 指定タスクの状態（completed / needsAction）やタイトルを更新します
    parameters_json_schema: |
      {
        "type": "object",
        "properties": {
          "taskId": {"type": "string", "description": "更新対象のタスクID"},
          "status": {"type": "string", "description": "completed または needsAction"},
          "title": {"type": "string", "description": "新しいタイトル（任意）"}
        },
        "required": ["taskId", "status"]
      }
    approval: ConfirmEachTime
    kind:
      type: http_endpoint
      config:
        method: Patch
        url_template: https://tasks.googleapis.com/tasks/v1/lists/@default/tasks/{taskId}
        auth:
          type: google_oauth
          scopes:
            - https://www.googleapis.com/auth/tasks
---
ユーザーのToDo管理やリマインダー整理には `gtasks_list`, `gtasks_create`, `gtasks_patch` を利用してください。
