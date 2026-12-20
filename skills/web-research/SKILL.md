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
最新情報・ニュース・リリース情報・イベント日程・価格など時点依存の質問では、推測で回答せず必ず検索または `web_fetch` で一次情報を確認してください。

## 調査手順
1. 「今日」「今週」「最新」など相対的な日時を含む質問では、先に `current_time` で現在日時を確認してから検索語を組み立ててください。
2. 公式ドキュメント・発表ページ・一次ソースのURLが見つかり、詳細確認が必要な場合は `web_fetch` で本文を読み取ってください。
3. 回答末尾には参照した情報源のURLを箇条書きで明記してください。

## X (Twitter) 情報の取得
- xAI / Grok 系モデルで `X検索`（`x_search`）が有効な場合は、サーバー側のX検索を使って最新ポストを直接確認してください。
- それ以外のモデル、または `x_search` 無効時にXの投稿・公式告知を探す場合は、通常のWeb検索に加えて `site:x.com <キーワード>` や `site:x.com/<アカウント>` のクエリを併用してください。
- 個別の投稿URL（`https://x.com/.../status/...` や `https://twitter.com/.../status/...`）を読む場合は、`x.com` へ直接 `web_fetch` してもログイン壁で本文が取れないため、公開oEmbedエンドポイント `https://publish.twitter.com/oembed?url=<投稿URL>` を `web_fetch` して投稿本文と投稿者を確認してください。
- X側のアクセス制限や検索インデックス未反映により投稿内容を確認できなかった場合は、内容を推測・補完せず「取得できなかった」と明示し、必要であれば Grok モデル＋Web検索の「X検索」ONを提案してください。
