package dev.oragent.app.ui

import uniffi.or_core.Skill
import uniffi.or_core.SkillSummary
import uniffi.or_core.SkillTemplateInfo
import java.util.Locale

internal fun formatTokenCount(totalTokens: Int): String =
    String.format(Locale.US, "%,d", totalTokens)

enum class AppLanguage { JAPANESE, ENGLISH }

enum class ThemeMode { LIGHT, DARK }

interface AppStrings {
    val isEnglish: Boolean
    val untitledChat: String
    val imageChatTitle: String

    // Drawer & top bar
    val newChat: String
    val delete: String
    val history: String
    val noModelSelected: String
    fun apiKeyLabel(maskedHint: String?): String
    fun googleWorkspaceLabel(connected: Boolean): String
    val settings: String
    val language: String
    val theme: String
    val languageJapanese: String
    val languageEnglish: String
    val themeLight: String
    val themeDark: String

    // Banners
    val missingApiKeyBanner: String
    val setupAction: String
    val dismissAction: String
    fun compatibilityModelLacksTools(modelId: String, skillName: String): String
    fun compatibilityClientWebSearchRequiresTools(modelId: String): String
    fun compatibilityContextBelowSkill(modelId: String, currentCtx: Int, recommendedCtx: Int): String

    // Placeholder
    val placeholderTitle: String
    val placeholderBody: String
    val chooseModel: String
    val manageSkills: String

    // Composer
    val webSearchOff: String
    val webSearchOpenRouterAuto: String
    val webSearchOpenRouterExa: String
    val webSearchOpenRouterNative: String
    val webSearchOpenRouterPerplexity: String
    val webSearchLocalDdg: String
    val webSearchChipOff: String
    fun webSearchChipOpenRouter(engine: String): String
    val webSearchChipDdg: String
    fun webSearchXSearchToggle(enabled: Boolean): String
    fun skillsActive(count: Int): String
    val selectSkills: String
    val attachImage: String
    val removeImageDesc: String
    val imageLimitReached: String
    val imageLoadFailed: String
    val messagePlaceholder: String
    val send: String
    val stop: String

    // Messages
    val generatingResponse: String
    val reasoningExpanded: String
    val reasoningCollapsed: String
    fun toolsExpanded(count: Int): String
    fun toolsCollapsed(count: Int): String
    fun toolsRunning(count: Int): String
    val copyAction: String
    val reasoningShowAction: String
    val reasoningHideAction: String
    val addImageMenu: String
    val composerMoreActions: String
    val toolStatusRunning: String
    val toolStatusAwaitingApproval: String
    val toolStatusSucceeded: String
    val toolStatusDenied: String
    val toolStatusFailed: String
    val argsLabel: String
    val resultLabel: String
    val sourcesLabel: String
    fun usageSummary(totalTokens: Int, webSearches: Int): String

    // API key dialog
    val apiKeyDialogTitle: String
    fun apiKeyCurrentHint(masked: String): String
    val apiKeyInstruction: String
    val cancel: String
    val save: String

    // Google Workspace OAuth dialog
    val workspaceDialogTitle: String
    val workspaceStatusConnected: String
    val workspaceStatusNotConnected: String
    val workspaceHintBody: String
    val workspaceClientIdLabel: String
    val workspaceClientSecretLabel: String
    val workspaceSignInBrowser: String
    val workspaceSigningIn: String
    val workspaceManualTokenLabel: String
    val workspaceSaveManualToken: String
    val workspaceDisconnect: String

    // Tool approval
    val toolApprovalTitle: String
    fun toolApprovalMessage(skillId: String): String
    val deny: String
    val allowAndRun: String

    // Model picker
    fun selectModelTitle(count: Int): String
    val refresh: String
    val loading: String
    val modelSearchPlaceholder: String
    val filterPinned: String
    val filterTools: String
    val filterReasoning: String
    val filterVision: String
    val autoOrFree: String

    // Skills & Templates
    val skillsTitle: String
    val addSkillMd: String
    val skillsSubtitle: String
    val bundledBadge: String
    val customBadge: String
    val templatesSectionTitle: String
    val installTemplateButton: String
    val viewDetails: String
    val skillInstructionsLabel: String
    val noInstructions: String
    fun boundToolsLabel(count: Int): String
    val close: String
    val importSkillTitle: String
    val importSkillHint: String
    val importConfirm: String
    val defaultSkillTemplate: String

    // Memory
    fun memoryDrawerLabel(count: Int): String
    val memorySheetTitle: String
    val memorySheetSubtitle: String
    val memoryAddButton: String
    val memoryEmptyState: String
    val memoryClearAll: String
    val memoryClearAllConfirmTitle: String
    val memoryClearAllConfirmBody: String
    val memoryEdit: String
    val memoryDialogAddTitle: String
    val memoryDialogEditTitle: String
    val memoryKeyLabel: String
    val memoryContentLabel: String

    // Errors
    val errMissingApiKey: String
    val errInvalidApiKey: String
    fun errModelNotFound(modelId: String): String
    fun errSkillNotFound(skillId: String): String
    fun errConversationNotFound(conversationId: String): String
    fun errInvalidSkillFormat(reason: String): String
    fun errInvalidMemory(reason: String): String
    fun errMemoryNotFound(idOrKey: String): String
    fun errIncompatibleSkillTools(modelId: String, skillId: String): String
    fun errModelLacksVisionSupport(modelId: String): String
    fun errInvalidImage(reason: String): String
    fun errMaxToolRounds(maxRounds: Int): String
    fun errApi(status: Int, detail: String): String
    fun errNetwork(reason: String): String
    fun errStorage(reason: String): String
    fun errAuthRequired(provider: String, detail: String): String
    fun errOAuth(reason: String): String
    fun errLocation(reason: String): String
    val errUnknown: String
    val apiKeyInvalidCharsMessage: String
}

object JapaneseStrings : AppStrings {
    override val isEnglish = false
    override val untitledChat = "新しいチャット"
    override val imageChatTitle = "画像チャット"

    override val newChat = "＋ 新規"
    override val delete = "削除"
    override val history = "≡ 履歴"
    override val noModelSelected = "モデル未選択"
    override fun apiKeyLabel(maskedHint: String?) =
        if (maskedHint != null) "APIキー設定 ($maskedHint)" else "OpenRouter APIキーを設定"
    override fun googleWorkspaceLabel(connected: Boolean) =
        if (connected) "Google Workspace 連携済み ✓" else "Google Workspace 連携"
    override val settings = "設定"
    override val language = "言語"
    override val theme = "テーマ"
    override val languageJapanese = "日本語"
    override val languageEnglish = "English"
    override val themeLight = "ライト"
    override val themeDark = "ダーク"

    override val missingApiKeyBanner =
        "OpenRouterのAPIキーが未設定です。タップしてAndroid Keystoreに保存してください。"
    override val setupAction = "設定する"
    override val dismissAction = "閉じる"
    override fun compatibilityModelLacksTools(modelId: String, skillName: String) =
        "「$modelId」はクライアントTool Calling非対応のため、スキル「$skillName」はプロンプト指示のみ適用されます。"
    override fun compatibilityClientWebSearchRequiresTools(modelId: String) =
        "「$modelId」ではローカルDDG検索を実行できません。OpenRouter検索モードへの切替を推奨します。"
    override fun compatibilityContextBelowSkill(modelId: String, currentCtx: Int, recommendedCtx: Int) =
        "「$modelId」のコンテキスト長 ($currentCtx) がスキル推奨値 ($recommendedCtx) を下回っています。"

    override val placeholderTitle = "OpenRouter + スキル対応チャット"
    override val placeholderBody =
        "チャットで「Googleカレンダーのスキルをインストールして」と指示するか、下部のチップからスキルやWeb検索を有効化できます。"
    override val chooseModel = "モデルを選ぶ"
    override val manageSkills = "スキルを設定"

    override val webSearchOff = "Web検索: OFF"
    override val webSearchOpenRouterAuto = "OpenRouter検索 (Auto / 推奨)"
    override val webSearchOpenRouterExa = "OpenRouter検索 (Exa)"
    override val webSearchOpenRouterNative = "OpenRouter検索 (Native Provider)"
    override val webSearchOpenRouterPerplexity = "OpenRouter検索 (Perplexity)"
    override val webSearchLocalDdg = "ローカル検索 (DuckDuckGo / 追加料金なし)"
    override val webSearchChipOff = "Web検索: OFF"
    override fun webSearchChipOpenRouter(engine: String) = "Web検索: OR ($engine)"
    override val webSearchChipDdg = "Web検索: DDG"
    override fun webSearchXSearchToggle(enabled: Boolean) =
        if (enabled) "✓ X検索を含む (Grok向け)" else "X検索を含む (Grok向け)"
    override fun skillsActive(count: Int) = "スキル ($count) 有効"
    override val selectSkills = "スキル"
    override val attachImage = "＋ 画像"
    override val removeImageDesc = "画像を削除"
    override val imageLimitReached = "画像は1回あたり最大4枚まで添付できます。"
    override val imageLoadFailed = "画像を読み込めませんでした。"
    override val messagePlaceholder = "メッセージを入力…"
    override val send = "送信"
    override val stop = "停止"

    override val generatingResponse = "応答を生成中…"
    override val reasoningExpanded = "▼ 思考過程 (Reasoning)"
    override val reasoningCollapsed = "▶ 思考過程を表示"
    override fun toolsExpanded(count: Int) = "⚡ ${count}件のアクションを実行済み ▾"
    override fun toolsCollapsed(count: Int) = "⚡ ${count}件のアクションを実行済み ▸"
    override fun toolsRunning(count: Int) = "⚡ ${count}件のアクションを実行中 ▸"
    override val copyAction = "コピー"
    override val reasoningShowAction = "思考プロセスを見る"
    override val reasoningHideAction = "思考プロセスを隠す"
    override val addImageMenu = "画像を追加"
    override val composerMoreActions = "その他の操作"
    override val toolStatusRunning = "実行中…"
    override val toolStatusAwaitingApproval = "承認待ち"
    override val toolStatusSucceeded = "完了"
    override val toolStatusDenied = "拒否"
    override val toolStatusFailed = "エラー"
    override val argsLabel = "Args:"
    override val resultLabel = "Result:"
    override val sourcesLabel = "参照元:"
    override fun usageSummary(totalTokens: Int, webSearches: Int) =
        if (webSearches > 0) "${formatTokenCount(totalTokens)} tok · Web検索 ${webSearches}回" else "${formatTokenCount(totalTokens)} tok"

    override val apiKeyDialogTitle = "OpenRouter APIキー"
    override fun apiKeyCurrentHint(masked: String) =
        "現在: $masked (Android Keystoreで暗号化保存)"
    override val apiKeyInstruction =
        "sk-or-v1-... 形式のキーを入力してください。SQLiteには保存されず、Android Keystoreで暗号化されます。"
    override val cancel = "キャンセル"
    override val save = "保存"

    override val workspaceDialogTitle = "Google Workspace 連携"
    override val workspaceStatusConnected = "状態: OAuthトークン連携済み (Keystore暗号化保存)"
    override val workspaceStatusNotConnected = "状態: 未連携"
    override val workspaceHintBody =
        "Google Calendar や Google Drive のREST APIスキルを使う場合は、Google Cloud の Desktop OAuth Client ID を入力してPKCEログインするか、アクセストークンを保存してください。"
    override val workspaceClientIdLabel = "OAuth Client ID (.apps.googleusercontent.com)"
    override val workspaceClientSecretLabel = "Client Secret (任意)"
    override val workspaceSignInBrowser = "ブラウザでGoogleログイン (PKCE)"
    override val workspaceSigningIn = "ブラウザ認証を待機中…"
    override val workspaceManualTokenLabel = "または Access Token (ya29....) を直接貼り付け"
    override val workspaceSaveManualToken = "トークンを保存"
    override val workspaceDisconnect = "連携解除"

    override val toolApprovalTitle = "ツール・スキル実行の確認"
    override fun toolApprovalMessage(skillId: String) =
        "「$skillId」が以下の操作の許可を求めています:"
    override val deny = "拒否"
    override val allowAndRun = "許可して実行"

    override fun selectModelTitle(count: Int) = "モデルを選択 ($count)"
    override val refresh = "更新"
    override val loading = "取得中…"
    override val modelSearchPlaceholder = "モデル名・IDで検索 (例: claude, gemini, deepseek)"
    override val filterPinned = "★ ピン留め"
    override val filterTools = "Tools対応"
    override val filterReasoning = "Reasoning"
    override val filterVision = "Vision"
    override val autoOrFree = "Auto/Free"

    override val skillsTitle = "スキル管理"
    override val addSkillMd = "＋ SKILL.md 追加"
    override val skillsSubtitle =
        "チャットから指示してスキルを追加することも、下のテンプレートからワンタップで追加することもできます。"
    override val bundledBadge = "同梱"
    override val customBadge = "カスタム"
    override val templatesSectionTitle = "テンプレートから追加 (Google Calendar / Workspace)"
    override val installTemplateButton = "追加して有効化"
    override val viewDetails = "詳細を見る"
    override val skillInstructionsLabel = "システム指示:"
    override val noInstructions = "(指示本文なし)"
    override fun boundToolsLabel(count: Int) = "バインド済みツール ($count):"
    override val close = "閉じる"
    override val importSkillTitle = "SKILL.md をインポート"
    override val importSkillHint =
        "YAMLフロントマター (id, name, tools) とMarkdown指示本文を入力してください。"
    override val importConfirm = "登録して有効化"
    override val defaultSkillTemplate = """
---
id: custom-assistant
name: カスタム調査スキル
description: Web検索を使って要点を3行でまとめるスキル
tools:
  - name: openrouter_web_search
    description: OpenRouterのWeb検索を実行します
    approval: AlwaysAllow
    kind:
      type: openrouter_server_web_search
      engine: Auto
      max_results: 5
---
回答は結論を先に3行で述べ、その後に根拠URLを列挙してください。
""".trimIndent()

    override fun memoryDrawerLabel(count: Int) = if (count > 0) "メモリ ($count)" else "メモリ"
    override val memorySheetTitle = "メモリ"
    override val memorySheetSubtitle =
        "すべてのチャットで共有される長期記憶です。チャットで「覚えておいて」と指示しても自動保存されます。"
    override val memoryAddButton = "＋ 追加"
    override val memoryEmptyState = "保存されたメモリはまだありません。"
    override val memoryClearAll = "すべて削除"
    override val memoryClearAllConfirmTitle = "メモリをすべて削除しますか？"
    override val memoryClearAllConfirmBody =
        "全チャット共通のメモリがすべて削除されます。この操作は取り消せません。"
    override val memoryEdit = "編集"
    override val memoryDialogAddTitle = "メモリを追加"
    override val memoryDialogEditTitle = "メモリを編集"
    override val memoryKeyLabel = "キー (任意・例: timezone, reply_style)"
    override val memoryContentLabel = "記憶する内容 (最大500文字)"

    override val errMissingApiKey =
        "OpenRouter APIキーが設定されていません。右上の「Key」から保存してください。"
    override val errInvalidApiKey =
        "APIキーまたはトークンに使用できない文字が含まれています。半角英数字のみで再入力してください。"
    override fun errModelNotFound(modelId: String) = "モデルが見つかりません: $modelId"
    override fun errSkillNotFound(skillId: String) = "スキルが見つかりません: $skillId"
    override fun errConversationNotFound(conversationId: String) = "会話が見つかりません: $conversationId"
    override fun errInvalidSkillFormat(reason: String) = "SKILL.mdの形式が不正です: $reason"
    override fun errInvalidMemory(reason: String) = "メモリの内容が不正です: $reason"
    override fun errMemoryNotFound(idOrKey: String) = "メモリが見つかりません: $idOrKey"
    override fun errIncompatibleSkillTools(modelId: String, skillId: String) =
        "モデル「$modelId」はスキル「$skillId」のツール呼び出しに対応していません。"
    override fun errModelLacksVisionSupport(modelId: String) =
        "モデル「$modelId」は画像入力 (Vision) に対応していません。画像対応モデルに切り替えてください。"
    override fun errInvalidImage(reason: String) = "画像を処理できませんでした: $reason"
    override fun errMaxToolRounds(maxRounds: Int) =
        "ツール呼び出しの上限回数 ($maxRounds 回) に達したため中断しました。"
    override fun errApi(status: Int, detail: String) = "OpenRouter APIエラー (HTTP $status): $detail"
    override fun errNetwork(reason: String) = "通信エラー: $reason"
    override fun errStorage(reason: String) = "ストレージエラー: $reason"
    override fun errAuthRequired(provider: String, detail: String) = "認証が必要 ($provider): $detail"
    override fun errOAuth(reason: String) = "OAuth認証エラー: $reason"
    override fun errLocation(reason: String) = "位置情報エラー: $reason"
    override val errUnknown = "不明なエラーが発生しました"
    override val apiKeyInvalidCharsMessage =
        "APIキーに使用できない文字が含まれています。半角英数字のみで入力してください。"
}

object EnglishStrings : AppStrings {
    override val isEnglish = true
    override val untitledChat = "New Chat"
    override val imageChatTitle = "Image Chat"

    override val newChat = "＋ New"
    override val delete = "Delete"
    override val history = "≡ History"
    override val noModelSelected = "No model selected"
    override fun apiKeyLabel(maskedHint: String?) =
        if (maskedHint != null) "API key ($maskedHint)" else "Set OpenRouter API key"
    override fun googleWorkspaceLabel(connected: Boolean) =
        if (connected) "Google Workspace Connected ✓" else "Google Workspace Auth"
    override val settings = "Settings"
    override val language = "Language"
    override val theme = "Theme"
    override val languageJapanese = "日本語"
    override val languageEnglish = "English"
    override val themeLight = "Light"
    override val themeDark = "Dark"

    override val missingApiKeyBanner =
        "OpenRouter API key is not set. Tap to save it securely in Android Keystore."
    override val setupAction = "Set up"
    override val dismissAction = "Dismiss"
    override fun compatibilityModelLacksTools(modelId: String, skillName: String) =
        "\"$modelId\" does not support client tool calling, so skill \"$skillName\" will apply its prompt instructions only."
    override fun compatibilityClientWebSearchRequiresTools(modelId: String) =
        "\"$modelId\" cannot run local DuckDuckGo search. Switching to OpenRouter web search is recommended."
    override fun compatibilityContextBelowSkill(modelId: String, currentCtx: Int, recommendedCtx: Int) =
        "\"$modelId\" context length ($currentCtx) is below the skill's recommended minimum ($recommendedCtx)."

    override val placeholderTitle = "OpenRouter Chat with Skills"
    override val placeholderBody =
        "Ask in chat to install a skill (e.g. \"Install the Google Calendar skill\"), or enable web search and skills below."
    override val chooseModel = "Choose Model"
    override val manageSkills = "Manage Skills"

    override val webSearchOff = "Web search: OFF"
    override val webSearchOpenRouterAuto = "OpenRouter Search (Auto / recommended)"
    override val webSearchOpenRouterExa = "OpenRouter Search (Exa)"
    override val webSearchOpenRouterNative = "OpenRouter Search (Native Provider)"
    override val webSearchOpenRouterPerplexity = "OpenRouter Search (Perplexity)"
    override val webSearchLocalDdg = "Local Search (DuckDuckGo / no extra fee)"
    override val webSearchChipOff = "Search: OFF"
    override fun webSearchChipOpenRouter(engine: String) = "Web search: OR ($engine)"
    override val webSearchChipDdg = "Web search: DDG"
    override fun webSearchXSearchToggle(enabled: Boolean) =
        if (enabled) "✓ Include X search (Grok)" else "Include X search (Grok)"
    override fun skillsActive(count: Int) = "Skills ($count) active"
    override val selectSkills = "Skills"
    override val attachImage = "＋ Image"
    override val removeImageDesc = "Remove image"
    override val imageLimitReached = "You can attach up to 4 images per message."
    override val imageLoadFailed = "Failed to load the selected image."
    override val messagePlaceholder = "Type a message…"
    override val send = "Send"
    override val stop = "Stop"

    override val generatingResponse = "Generating response…"
    override val reasoningExpanded = "▼ Reasoning"
    override val reasoningCollapsed = "▶ Show reasoning"
    override fun toolsExpanded(count: Int) = "⚡ $count actions completed ▾"
    override fun toolsCollapsed(count: Int) = "⚡ $count actions completed ▸"
    override fun toolsRunning(count: Int) = "⚡ Running $count actions ▸"
    override val copyAction = "Copy"
    override val reasoningShowAction = "Show reasoning"
    override val reasoningHideAction = "Hide reasoning"
    override val addImageMenu = "Add image"
    override val composerMoreActions = "More actions"
    override val toolStatusRunning = "Running…"
    override val toolStatusAwaitingApproval = "Awaiting approval"
    override val toolStatusSucceeded = "Done"
    override val toolStatusDenied = "Denied"
    override val toolStatusFailed = "Error"
    override val argsLabel = "Args:"
    override val resultLabel = "Result:"
    override val sourcesLabel = "Sources:"
    override fun usageSummary(totalTokens: Int, webSearches: Int) =
        if (webSearches > 0) "${formatTokenCount(totalTokens)} tok · Web search ×$webSearches" else "${formatTokenCount(totalTokens)} tok"

    override val apiKeyDialogTitle = "OpenRouter API Key"
    override fun apiKeyCurrentHint(masked: String) =
        "Current: $masked (encrypted with Android Keystore)"
    override val apiKeyInstruction =
        "Enter a key starting with sk-or-v1-.... It is encrypted via Android Keystore and never stored in SQLite."
    override val cancel = "Cancel"
    override val save = "Save"

    override val workspaceDialogTitle = "Google Workspace Integration"
    override val workspaceStatusConnected = "Status: OAuth connected (encrypted in Android Keystore)"
    override val workspaceStatusNotConnected = "Status: Not connected"
    override val workspaceHintBody =
        "To use Google Calendar or Google Drive REST API skills, enter a Google Cloud Desktop OAuth Client ID and sign in via PKCE, or paste an access token."
    override val workspaceClientIdLabel = "OAuth Client ID (.apps.googleusercontent.com)"
    override val workspaceClientSecretLabel = "Client Secret (optional)"
    override val workspaceSignInBrowser = "Sign in with Google (PKCE)"
    override val workspaceSigningIn = "Waiting for browser sign-in…"
    override val workspaceManualTokenLabel = "Or paste Access Token (ya29....) directly"
    override val workspaceSaveManualToken = "Save Token"
    override val workspaceDisconnect = "Disconnect"

    override val toolApprovalTitle = "Confirm Tool / Skill Action"
    override fun toolApprovalMessage(skillId: String) =
        "\"$skillId\" requests permission for the following action:"
    override val deny = "Deny"
    override val allowAndRun = "Allow & Run"

    override fun selectModelTitle(count: Int) = "Select Model ($count)"
    override val refresh = "Refresh"
    override val loading = "Loading…"
    override val modelSearchPlaceholder = "Search by model name or ID (e.g. claude, gemini, deepseek)"
    override val filterPinned = "★ Pinned"
    override val filterTools = "Tools"
    override val filterReasoning = "Reasoning"
    override val filterVision = "Vision"
    override val autoOrFree = "Auto/Free"

    override val skillsTitle = "Skills"
    override val addSkillMd = "＋ Add SKILL.md"
    override val skillsSubtitle =
        "Ask in chat to install skills dynamically, or install ready-made templates below with one tap."
    override val bundledBadge = "Bundled"
    override val customBadge = "Custom"
    override val templatesSectionTitle = "Add from Templates (Google Calendar / Workspace)"
    override val installTemplateButton = "Install & Enable"
    override val viewDetails = "Details"
    override val skillInstructionsLabel = "System instructions:"
    override val noInstructions = "(No instructions)"
    override fun boundToolsLabel(count: Int) = "Tools ($count):"
    override val close = "Close"
    override val importSkillTitle = "Import SKILL.md"
    override val importSkillHint =
        "Enter YAML frontmatter (id, name, tools) and the Markdown instructions body."
    override val importConfirm = "Save & Enable"
    override val defaultSkillTemplate = """
---
id: custom-assistant
name: Custom Research Skill
description: Summarize key points in three lines using web search
tools:
  - name: openrouter_web_search
    description: Run OpenRouter web search
    approval: AlwaysAllow
    kind:
      type: openrouter_server_web_search
      engine: Auto
      max_results: 5
---
State the conclusion first in three lines, then list the source URLs.
""".trimIndent()

    override fun memoryDrawerLabel(count: Int) = if (count > 0) "Memory ($count)" else "Memory"
    override val memorySheetTitle = "Memory"
    override val memorySheetSubtitle =
        "Shared across all chats and included automatically. You can also ask in chat to remember or forget things."
    override val memoryAddButton = "＋ Add"
    override val memoryEmptyState = "No memories saved yet."
    override val memoryClearAll = "Clear all"
    override val memoryClearAllConfirmTitle = "Clear all memories?"
    override val memoryClearAllConfirmBody =
        "All cross-chat memories will be permanently removed."
    override val memoryEdit = "Edit"
    override val memoryDialogAddTitle = "Add Memory"
    override val memoryDialogEditTitle = "Edit Memory"
    override val memoryKeyLabel = "Key (optional, e.g. timezone, reply_style)"
    override val memoryContentLabel = "Memory content (max 500 chars)"

    override val errMissingApiKey =
        "OpenRouter API key is not configured. Save it from \"Key\" in the top right."
    override val errInvalidApiKey =
        "API key or token contains unsupported characters. Re-enter using printable ASCII characters only."
    override fun errModelNotFound(modelId: String) = "Model not found: $modelId"
    override fun errSkillNotFound(skillId: String) = "Skill not found: $skillId"
    override fun errConversationNotFound(conversationId: String) = "Conversation not found: $conversationId"
    override fun errInvalidSkillFormat(reason: String) = "Invalid SKILL.md format: $reason"
    override fun errInvalidMemory(reason: String) = "Invalid memory content: $reason"
    override fun errMemoryNotFound(idOrKey: String) = "Memory not found: $idOrKey"
    override fun errIncompatibleSkillTools(modelId: String, skillId: String) =
        "Model \"$modelId\" does not support tool calling required by skill \"$skillId\"."
    override fun errModelLacksVisionSupport(modelId: String) =
        "Model \"$modelId\" does not support image input (vision). Switch to a vision-capable model."
    override fun errInvalidImage(reason: String) = "Invalid image: $reason"
    override fun errMaxToolRounds(maxRounds: Int) =
        "Stopped because the tool call limit ($maxRounds rounds) was reached."
    override fun errApi(status: Int, detail: String) = "OpenRouter API error (HTTP $status): $detail"
    override fun errNetwork(reason: String) = "Network error: $reason"
    override fun errStorage(reason: String) = "Storage error: $reason"
    override fun errAuthRequired(provider: String, detail: String) = "Auth required ($provider): $detail"
    override fun errOAuth(reason: String) = "OAuth error: $reason"
    override fun errLocation(reason: String) = "Location error: $reason"
    override val errUnknown = "An unknown error occurred"
    override val apiKeyInvalidCharsMessage =
        "API key contains unsupported characters. Use printable ASCII characters only."
}

fun SkillSummary.localizedName(strings: AppStrings): String =
    if (strings.isEnglish) nameEn?.takeIf { it.isNotBlank() } ?: name else name

fun SkillSummary.localizedDescription(strings: AppStrings): String =
    if (strings.isEnglish) descriptionEn?.takeIf { it.isNotBlank() } ?: description else description

fun Skill.localizedName(strings: AppStrings): String =
    if (strings.isEnglish) nameEn?.takeIf { it.isNotBlank() } ?: name else name

fun Skill.localizedDescription(strings: AppStrings): String =
    if (strings.isEnglish) descriptionEn?.takeIf { it.isNotBlank() } ?: description else description

fun SkillTemplateInfo.localizedName(strings: AppStrings): String =
    if (strings.isEnglish) nameEn?.takeIf { it.isNotBlank() } ?: name else name

fun SkillTemplateInfo.localizedDescription(strings: AppStrings): String =
    if (strings.isEnglish) descriptionEn?.takeIf { it.isNotBlank() } ?: description else description
