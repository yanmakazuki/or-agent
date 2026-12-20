---
id: android-location
name: 位置情報 (Android)
description: Android端末の現在地（緯度・経度・周辺住所）を取得し、周辺の場所・天気・経路案内に活用するスキル
name_en: Device Location (Android)
description_en: Read the Android device's current location (latitude, longitude, and area name) for nearby places, weather, and directions.
tools:
  - name: current_location
    description: Android端末の現在位置（緯度・経度・精度・おおよその住所）を取得します
    parameters_json_schema: |
      {
        "type": "object",
        "properties": {
          "high_accuracy": {
            "type": "boolean",
            "description": "GPSによる高精度測位が必要な場合はtrue。市町村・駅周辺の検索や天気確認にはfalse（既定）で十分です。"
          }
        }
      }
    approval: ConfirmEachTime
    kind:
      type: builtin
      builtin: CurrentLocation
---
ユーザーの現在地が必要な質問（「近く」「現在地」「ここから」「今の場所の天気」「最寄り」等）に回答する際に `current_location` を呼び出してください。

- 周辺検索・天気・エリア案内には既定の `high_accuracy: false` を使い、番地レベルの正確な位置や徒歩ルート起点が必要な場合のみ `high_accuracy: true` を指定してください。
- 取得した地名・駅名・座標を使って、必要に応じてWeb検索と組み合わせて最新の周辺情報や天気を調べてください。
- 位置情報権限が拒否された場合や測位できない場合は、推測で場所を決めつけず、ユーザーにエリア名・駅名を尋ねるか権限許可を案内してください。
- プライバシー保護のため、取得した正確な緯度・経度や番地は `memory_save` で永続メモリに保存しないでください（ユーザーが明示的に「最寄り駅を覚えておいて」等と依頼した場合のみ一般的なエリア名にとどめてください）。
