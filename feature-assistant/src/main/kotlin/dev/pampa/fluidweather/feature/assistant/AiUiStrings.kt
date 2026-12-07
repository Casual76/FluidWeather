package dev.pampa.fluidweather.feature.assistant

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import dev.antigravity.fluidengine.ai.provider.ProviderId
import dev.antigravity.fluidengine.aiui.strings.FluidAiSettingsStrings
import dev.antigravity.fluidengine.aiui.strings.FluidAssistantStrings
import dev.antigravity.fluidengine.aiui.strings.FluidProviderGuide
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.pampa.fluidweather.core.ai.tools.ToolGroup
import dev.pampa.fluidweather.strings.R

/*
 * Le parole di `engine-ai-ui`, nelle due lingue dell'app. I default dell'engine sono italiani: lasciarne
 * uno solo e' una frase italiana in mezzo a una pagina inglese, quindi qui si passano **tutte**.
 * Dove l'app aveva gia' le sue parole (le righe di stato, gli errori, i tre tutorial delle chiavi) si
 * riusano quelle; il resto sta in `aiui.xml`. Le funzioni `assistantStrings` e `aiSettingsStrings` sono
 * pure (prendono un lettore di risorse) per un motivo: `AiUiStringsTest` le chiama con un lettore finto
 * e verifica che nessun campo resti al suo default italiano, anche quando l'engine ne aggiunge uno nuovo.
 * Il file e' stato scritto a partire dai campi delle due classi dell'engine 3.0.1.
 */

/** Le parole dell'overlay, della card e dei dettagli di un errore. */
@Composable
fun rememberAssistantStrings(): FluidAssistantStrings {
  val context = LocalContext.current
  val configuration = LocalConfiguration.current
  val language = FluidLanguage.of(context)
  return remember(configuration, language) { assistantStrings(language, context.resources::getString) }
}

/** Le parole delle impostazioni dell'assistente (chiavi, ordine, modelli, preferenze, ultime richieste, diagnostica). */
@Composable
fun rememberAiSettingsStrings(): FluidAiSettingsStrings {
  val context = LocalContext.current
  val configuration = LocalConfiguration.current
  val language = FluidLanguage.of(context)
  return remember(configuration, language) { aiSettingsStrings(language, context.resources::getString) }
}

internal fun assistantStrings(
  language: FluidLanguage = FluidLanguage.English,
  string: (Int) -> String,
): FluidAssistantStrings =
  FluidAssistantStrings.of(language).copy(
    title = string(R.string.ai_title),
    askPlaceholder = string(R.string.ai_ask_placeholder),
    listening = string(R.string.ai_status_listening),
    transcribing = string(R.string.ai_status_transcribing),
    classifying = string(R.string.ai_status_classifying),
    thinking = string(R.string.ai_status_thinking),
    thinkingDeep = string(R.string.aiui_thinking_deep),
    moreTools = string(R.string.ai_status_more_tools),
    deepModel = string(R.string.aiui_deep_model),
    deepSuffix = string(R.string.aiui_deep_suffix),
    parallel = string(R.string.ai_status_parallel),
    waiting = string(R.string.ai_status_waiting),
    switching = string(R.string.ai_status_switching),
    switchingWhy = string(R.string.aiui_switching_why),
    writing = string(R.string.ai_status_writing),
    needsConfirmation = string(R.string.ai_status_confirm),
    heardNothing = string(R.string.ai_heard_nothing),
    stopped = string(R.string.ai_interrupted),
    answerReady = string(R.string.ai_answer_ready),
    idleStatus = string(R.string.aiui_idle_status),
    dockDone = string(R.string.aiui_dock_done),
    reasonRateLimited = string(R.string.aiui_reason_rate_limited),
    reasonServer = string(R.string.aiui_reason_server),
    reasonTimeout = string(R.string.aiui_reason_timeout),
    reasonNetwork = string(R.string.aiui_reason_network),
    reasonToolUseFailed = string(R.string.aiui_reason_tool_use_failed),
    reasonModelUnavailable = string(R.string.aiui_reason_model_unavailable),
    reasonContextTooLong = string(R.string.aiui_reason_context_too_long),
    reasonBadRequest = string(R.string.aiui_reason_bad_request),
    reasonEmptyAnswer = string(R.string.aiui_reason_empty_answer),
    reasonParse = string(R.string.aiui_reason_parse),
    answeredBy = string(R.string.aiui_answered_by),
    theService = string(R.string.aiui_the_service),
    failNoKeys = string(R.string.ai_error_no_keys),
    failUnauthorized = string(R.string.ai_error_unauthorized),
    failRateLimitedIn = string(R.string.aiui_fail_rate_limited_in),
    failRateLimitedInNoSwitch = string(R.string.aiui_fail_rate_limited_in_no_switch),
    failRateLimited = string(R.string.ai_error_rate_limited_generic),
    failRateLimitedNoSwitch = string(R.string.aiui_fail_rate_limited_no_switch),
    failRateLimitedAll = string(R.string.aiui_fail_rate_limited_all),
    failNetwork = string(R.string.ai_error_network),
    failTimeout = string(R.string.ai_error_timeout),
    failBlocked = string(R.string.ai_error_blocked),
    failProvider = string(R.string.ai_error_provider),
    failModelUnavailable = string(R.string.ai_error_model_unavailable),
    failContextTooLong = string(R.string.ai_error_context_too_long),
    failMicrophone = string(R.string.ai_error_microphone),
    failTranscription = string(R.string.ai_error_transcription),
    failUnknown = string(R.string.ai_error_unknown),
    thisService = string(R.string.aiui_this_service),
    and = string(R.string.aiui_and),
    soon = string(R.string.aiui_soon),
    failTitleNoKeys = string(R.string.aiui_fail_title_no_keys),
    failTitleUnauthorized = string(R.string.aiui_fail_title_unauthorized),
    failTitleRateLimited = string(R.string.aiui_fail_title_rate_limited),
    failTitleNetwork = string(R.string.aiui_fail_title_network),
    failTitleTimeout = string(R.string.aiui_fail_title_timeout),
    failTitleBlocked = string(R.string.aiui_fail_title_blocked),
    failTitleProvider = string(R.string.aiui_fail_title_provider),
    failTitleModelUnavailable = string(R.string.aiui_fail_title_model_unavailable),
    failTitleContextTooLong = string(R.string.aiui_fail_title_context_too_long),
    failTitleMicrophone = string(R.string.aiui_fail_title_microphone),
    failTitleTranscription = string(R.string.aiui_fail_title_transcription),
    failTitleUnknown = string(R.string.aiui_fail_title_unknown),
    stop = string(R.string.ai_stop),
    send = string(R.string.ai_send),
    voice = string(R.string.ai_use_voice),
    newConversation = string(R.string.ai_new_conversation),
    tapToFinish = string(R.string.ai_tap_to_stop),
    confirm = string(R.string.ai_confirm),
    cancel = string(R.string.ai_cancel),
    close = string(R.string.aiui_close),
    finishedSpeaking = string(R.string.ai_listening_stop),
    details = string(R.string.aiui_details),
    examples = string(R.string.aiui_examples),
    failureDetailsTitle = string(R.string.aiui_failure_details_title),
    failureWhatHappened = string(R.string.aiui_failure_what_happened),
    failureService = string(R.string.aiui_failure_service),
    failureReason = string(R.string.aiui_failure_reason),
    failureServiceAnswer = string(R.string.aiui_failure_service_answer),
    failureCode = string(R.string.aiui_failure_code),
    failureNoCode = string(R.string.aiui_failure_no_code),
    failureTried = string(R.string.aiui_failure_tried),
    failureCopy = string(R.string.aiui_failure_copy),
    failureCopyHeader = string(R.string.aiui_failure_copy_header),
    failureCopyHttp = string(R.string.aiui_failure_copy_http),
    failureCopyAnswer = string(R.string.aiui_failure_copy_answer),
    failureCopyTechnical = string(R.string.aiui_failure_copy_technical),
    failureCopyService = string(R.string.aiui_failure_copy_service),
    failureCopyReason = string(R.string.aiui_failure_copy_reason),
    failureCopyTried = string(R.string.aiui_failure_copy_tried),
    // La frase di un gruppo di strumenti ("Leggo il nowcast..."): e' il solo punto in cui il dominio entra.
    statusFor = { key, _ ->
      if (ToolGroup.entries.any { it.statusKey == key }) string(AssistantStrings.statusRes(key)) else null
    },
  )

internal fun aiSettingsStrings(
  language: FluidLanguage = FluidLanguage.English,
  string: (Int) -> String,
): FluidAiSettingsStrings =
  FluidAiSettingsStrings.of(language).copy(
    enabledTitle = string(R.string.ai_enabled),
    enabledNeedsKey = string(R.string.ai_needs_key),
    enabledOn = string(R.string.ai_enabled_desc),
    enabledOff = string(R.string.aiui_enabled_off),
    keysTitle = string(R.string.ai_keys_section),
    keysDetail = string(R.string.aiui_keys_detail),
    keyVerifiedOn = string(R.string.aiui_key_verified_on),
    keySavedUnverified = string(R.string.aiui_key_saved_unverified),
    keyHowTo = string(R.string.aiui_key_how_to),
    keyClose = string(R.string.aiui_key_close),
    keyOpenConsole = string(R.string.ai_key_open_console),
    keyPlaceholderNew = string(R.string.aiui_key_placeholder_new),
    keyPlaceholderKeep = string(R.string.aiui_key_placeholder_keep),
    keyVerify = string(R.string.ai_key_verify),
    keyVerifying = string(R.string.ai_key_verifying),
    keyRemove = string(R.string.aiui_key_remove),
    keyValid = string(R.string.ai_key_verified),
    keyChosenFree = string(R.string.aiui_key_chosen_free),
    keyChosenPaid = string(R.string.aiui_key_chosen_paid),
    keyInvalid = string(R.string.ai_key_invalid),
    keyFailed = string(R.string.ai_key_failed),
    keyNoAnswer = string(R.string.aiui_key_no_answer),
    keyWrongProvider = string(R.string.aiui_key_wrong_provider),
    keyUnexpectedShape = string(R.string.aiui_key_unexpected_shape),
    keyTooShort = string(R.string.aiui_key_too_short),
    orderTitle = string(R.string.ai_order_section),
    orderDetail = string(R.string.ai_order_desc),
    orderDetailNoFailover = string(R.string.aiui_order_detail_no_failover),
    orderChat = string(R.string.ai_order_chat),
    orderStt = string(R.string.ai_order_stt),
    orderFirst = string(R.string.aiui_order_first),
    orderBackup = string(R.string.aiui_order_backup),
    orderMoveUp = string(R.string.ai_order_move_up),
    orderMoveDown = string(R.string.ai_order_move_down),
    orderDrag = string(R.string.aiui_order_drag),
    modelsTitle = string(R.string.ai_models_section),
    modelsDetail = string(R.string.aiui_models_detail),
    modelsDetailChatOnly = string(R.string.aiui_models_detail_chat_only),
    tierRouter = string(R.string.aiui_tier_router),
    tierChat = string(R.string.aiui_tier_chat),
    tierDeep = string(R.string.aiui_tier_deep),
    tierRouterHint = string(R.string.aiui_tier_router_hint),
    tierChatHint = string(R.string.aiui_tier_chat_hint),
    tierDeepHint = string(R.string.aiui_tier_deep_hint),
    modelSameAsChat = string(R.string.aiui_model_same_as_chat),
    modelAsChat = string(R.string.aiui_model_as_chat),
    modelTranscription = string(R.string.aiui_model_transcription),
    modelsRefresh = string(R.string.ai_models_refresh),
    modelsRefreshedAt = string(R.string.ai_models_updated),
    modelsNeverRead = string(R.string.aiui_models_never_read),
    pickerSearch = string(R.string.ai_model_search),
    filterTools = string(R.string.ai_model_filter_tools),
    filterReasoning = string(R.string.ai_model_filter_reasoning),
    filterFree = string(R.string.ai_model_filter_free),
    filterVision = string(R.string.aiui_filter_vision),
    sectionRecommended = string(R.string.ai_model_recommended),
    sectionFree = string(R.string.ai_model_free),
    sectionAll = string(R.string.ai_model_all),
    pickerNone = string(R.string.ai_model_none),
    pickerNoMatch = string(R.string.aiui_picker_no_match),
    fallbackAdd = string(R.string.ai_model_fallback),
    fallbackRemove = string(R.string.ai_model_remove_fallback),
    fallbackTag = string(R.string.aiui_fallback_tag),
    fallbacksFull = string(R.string.ai_model_fallbacks_full),
    chosen = string(R.string.aiui_chosen),
    metaContext = string(R.string.ai_model_context),
    metaPrice = string(R.string.ai_model_price),
    metaFree = string(R.string.aiui_meta_free),
    metaReasons = string(R.string.aiui_meta_reasons),
    metaSees = string(R.string.aiui_meta_sees),
    metaPdf = string(R.string.aiui_meta_pdf),
    orCredits = string(R.string.ai_openrouter_credits),
    orUnlimited = string(R.string.aiui_or_unlimited),
    orFreeTier = string(R.string.ai_openrouter_free_tier),
    orPaidTier = string(R.string.ai_openrouter_paid_tier),
    orCreditsUnknown = string(R.string.ai_openrouter_credits_unknown),
    orChosenFree = string(R.string.aiui_or_chosen_free),
    orChosenPaid = string(R.string.aiui_or_chosen_paid),
    orFreeToday = string(R.string.aiui_or_free_today),
    orPolicyTitle = string(R.string.aiui_or_policy_title),
    orPolicyAccount = string(R.string.aiui_or_policy_account),
    orPolicyDeny = string(R.string.aiui_or_policy_deny),
    orPolicyAccountDetail = string(R.string.aiui_or_policy_account_detail),
    orPolicyDenyDetail = string(R.string.aiui_or_policy_deny_detail),
    prefsTitle = string(R.string.ai_prefs_section),
    thinkingTitle = string(R.string.ai_thinking),
    thinkingDetail = string(R.string.aiui_thinking_detail),
    thinkingDetailAuto = string(R.string.aiui_thinking_detail_auto),
    thinkingAuto = string(R.string.aiui_thinking_auto),
    thinkingLow = string(R.string.ai_thinking_low),
    thinkingMedium = string(R.string.ai_thinking_medium),
    thinkingHigh = string(R.string.ai_thinking_high),
    speakTitle = string(R.string.ai_speak),
    speakDetail = string(R.string.ai_speak_desc),
    actionsTitle = string(R.string.ai_actions),
    actionsDetail = string(R.string.ai_actions_desc),
    failoverTitle = string(R.string.aiui_failover_title),
    failoverDetail = string(R.string.aiui_failover_detail),
    micTitle = string(R.string.ai_mic),
    micGranted = string(R.string.ai_mic_granted),
    micDenied = string(R.string.ai_mic_denied),
    micAllow = string(R.string.ai_mic_allow),
    privacyNote = string(R.string.ai_privacy_note),
    recentTitle = string(R.string.aiui_recent_title),
    recentDetail = string(R.string.aiui_recent_detail),
    recentSummary = string(R.string.aiui_recent_summary),
    recentGroups = string(R.string.aiui_recent_groups),
    recentTools = string(R.string.aiui_recent_tools),
    recentTokens = string(R.string.aiui_recent_tokens),
    recentWaited = string(R.string.aiui_recent_waited),
    diagTitle = string(R.string.diag_ai_section),
    diagState = string(R.string.diag_ai_state),
    diagOn = string(R.string.aiui_diag_on),
    diagOff = string(R.string.diag_ai_off),
    diagQuota = string(R.string.aiui_diag_quota),
    diagQuotaTokens = string(R.string.aiui_diag_quota_tokens),
    diagQuotaRequests = string(R.string.aiui_diag_quota_requests),
    diagRequests = string(R.string.diag_ai_requests),
    diagNone = string(R.string.diag_ai_none),
    guides = mapOf(
      ProviderId.GROQ to FluidProviderGuide(
        tagline = string(R.string.aiui_guide_groq_tagline),
        consoleUrl = "https://console.groq.com/keys",
        consoleHost = "console.groq.com",
        placeholder = "gsk_…",
        steps = listOf(
          string(R.string.ai_tutorial_groq_1),
          string(R.string.ai_tutorial_groq_2),
          string(R.string.ai_tutorial_groq_3),
          string(R.string.ai_tutorial_groq_4),
        ),
      ),
      ProviderId.GEMINI to FluidProviderGuide(
        tagline = string(R.string.aiui_guide_gemini_tagline),
        consoleUrl = "https://aistudio.google.com/apikey",
        consoleHost = "aistudio.google.com",
        placeholder = "AIza…",
        steps = listOf(
          string(R.string.ai_tutorial_gemini_1),
          string(R.string.ai_tutorial_gemini_2),
          string(R.string.ai_tutorial_gemini_3),
          string(R.string.ai_tutorial_gemini_4),
        ),
      ),
      ProviderId.OPENROUTER to FluidProviderGuide(
        tagline = string(R.string.aiui_guide_openrouter_tagline),
        consoleUrl = "https://openrouter.ai/settings/keys",
        consoleHost = "openrouter.ai",
        placeholder = "sk-or-…",
        steps = listOf(
          string(R.string.ai_tutorial_openrouter_1),
          string(R.string.ai_tutorial_openrouter_2),
          string(R.string.ai_tutorial_openrouter_3),
          string(R.string.ai_tutorial_openrouter_4),
        ),
        extraUrl = "https://openrouter.ai/settings/credits",
        extraLabel = string(R.string.ai_openrouter_add_credits),
      ),
    ),
  )
