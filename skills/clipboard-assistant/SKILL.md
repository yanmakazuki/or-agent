---
id: clipboard-assistant
name: クリップボード連携
description: 端末のクリップボード読み書き（書き込み時は毎回確認）を行うAndroid連携スキル
tools:
  - name: read_clipboard
    description: Android端末の現在のクリップボード文字列を読み取ります
    parameters_json_schema: |
      {"type":"object","properties":{}}
    approval: AlwaysAllow
    kind:
      type: host_bridge
      capability: clipboard.read
  - name: write_clipboard
    description: 生成したテキストをAndroid端末のクリップボードにコピーします
    parameters_json_schema: |
      {"type":"object","properties":{"text":{"type":"string","description":"コピーする文字列"}},"required":["text"]}
    approval: ConfirmEachTime
    kind:
      type: host_bridge
      capability: clipboard.write
---
ユーザーが「クリップボードの内容を翻訳・要約して」と依頼した場合は `read_clipboard` を呼び出してください。
結果をクリップボードへ書き戻す場合は `write_clipboard` を使用してください。
