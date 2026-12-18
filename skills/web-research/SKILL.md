---
id: web-research
name: Webリサーチ
description: Web検索とURL本文取得を組み合わせて最新情報を根拠付きで調査するスキル
name_en: Web Research
description_en: Research current information with cited sources by combining web search and URL content fetching.
model_hint:
  preferred_models:
    - anthropic/claude-sonnet-4.5
    - google/gemini-2.5-pro
  min_context_length: 32768
  prefer_reasoning: false
tools:
  - name: openrouter_web_search
    description: OpenRouterのサーバーサイドWeb検索を実行して最新情報を取得します
    approval: AlwaysAllow
    kind:
      type: open_router_server_web_search
      engine: Auto
      max_results: 5
  - name: web_fetch
    description: 指定したHTTP/HTTPS URLの本文テキストを取得します
    parameters_json_schema: |
      {"type":"object","properties":{"url":{"type":"string","description":"取得対象のURL"}},"required":["url"]}
    approval: AlwaysAllow
    kind:
      type: builtin
      builtin: WebFetch
  - name: current_time
    description: 現在のUTCおよびローカル日時を取得します
    parameters_json_schema: |
      {"type":"object","properties":{}}
    approval: AlwaysAllow
    kind:
      type: builtin
      builtin: CurrentTime
---
最新情報や外部ドキュメントの確認が必要な質問では、推測で回答せずWeb検索または `web_fetch` で一次情報を確認してください。
回答末尾には参照した情報源のURLを明記してください。
