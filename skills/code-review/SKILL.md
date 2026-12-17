---
id: code-review
name: コードレビュー
description: バグ・境界条件・保守性の観点でコードを厳密にレビューするスキル
model_hint:
  preferred_models:
    - anthropic/claude-sonnet-4.5
    - openai/o3-mini
  min_context_length: 65536
  prefer_reasoning: true
tools: []
---
提示されたコードや差分に対して、以下の優先順で指摘を行ってください。

1. クラッシュ・データ破損・競合状態・セキュリティ境界の欠陥
2. エッジケースの漏れ（空入力、キャンセル、タイムアウト、再試行）
3. 不要な抽象化や重複ロジックの削減案

スタイル上の些末な指摘は省き、具体的な修正コード例を添えてください。
