package dev.pampa.fluidweather.feature.assistant

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistClient
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistConsent
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistConsentState
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistEntry
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistError
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistPage
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistReceipt
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistStatus
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistTexts
import dev.antigravity.fluidengine.aiui.aria.FluidAskAria
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaNote
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaNoteKind
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaState
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaStrings
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaTurn
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaUnavailable
import dev.antigravity.fluidengine.aiui.aria.fluidAskAriaState
import dev.antigravity.fluidengine.aiui.chat.FluidComposerPagePill
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidRadius
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSheetDetent
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.GlassBackdropState
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.pampa.fluidweather.core.ai.AiAssistant
import dev.pampa.fluidweather.core.ai.AriaAssistSession
import dev.pampa.fluidweather.core.ai.AriaContinueResult
import dev.pampa.fluidweather.core.ai.AriaPreferences
import dev.pampa.fluidweather.core.ai.AriaTurnSnapshot
import dev.pampa.fluidweather.strings.R
import java.text.NumberFormat
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** Mappa pura dallo stato del ponte (`AriaTurnSnapshot`) al turno `FluidAskAriaTurn`. */
internal object AriaTurnMapper {
  fun toFluidTurn(
    snapshot: AriaTurnSnapshot,
    languageTag: String,
    waitingConfirmLine: String,
    pageSentNote: (String, Int) -> String,
  ): FluidAskAriaTurn {
    val p = snapshot.progress
    val receiptNotes = p.receipts.map { receipt ->
      FluidAskAriaNote(
        text = receipt.line,
        kind = when (receipt.outcome) {
          AiAssistReceipt.OutcomeUncertain -> FluidAskAriaNoteKind.Uncertain
          AiAssistReceipt.OutcomeFailed -> FluidAskAriaNoteKind.Failed
          else -> FluidAskAriaNoteKind.Done
        },
      )
    }
    val pageTitle = snapshot.sentPageTitle
    val pageChars = snapshot.sentPageChars
    val pageNote = if (p.done && pageTitle != null && pageChars != null) {
      listOf(FluidAskAriaNote(pageSentNote(pageTitle, pageChars), FluidAskAriaNoteKind.Info))
    } else {
      emptyList()
    }
    return FluidAskAriaTurn(
      id = snapshot.id,
      question = snapshot.question,
      state = fluidAskAriaState(
        finished = p.finished,
        failed = p.error != null,
        hasText = p.text.isNotEmpty(),
        thinking = p.status?.thinking != false,
      ),
      status = if (p.awaitingConfirmation) waitingConfirmLine else p.status?.line,
      answer = p.text,
      steps = p.steps,
      workMillis = p.workMillis,
      notes = receiptNotes + pageNote,
      error = p.error?.message(languageTag),
      retryable = p.retryable,
    )
  }
}

/**
 * Traduce lo stato di PampAI (`AiAssistStatus`) nel descrittore F9.17 di `FluidAskAriaHome`:
 * `null` quando Aria e' pronta, altrimenti la riga esatta di `AiAssistEntry` e la sua azione
 * (`Installa PampAI`, `Aggiorna PampAI`, `Apri PampAI`, oppure nessuna azione se `not_authorized`).
 */
internal fun ariaUnavailableFor(
  status: AiAssistStatus?,
  languageTag: String,
  checkingNote: String,
  fallbackNote: String,
  onAction: (String) -> Unit,
): FluidAskAriaUnavailable? {
  if (status == null) {
    return FluidAskAriaUnavailable(note = checkingNote)
  }
  val entry = AiAssistEntry.of(status, languageTag)
  if (entry.enabled) return null
  return FluidAskAriaUnavailable(
    note = entry.note ?: fallbackNote,
    actionLabel = entry.actionLabel,
    onAction = entry.action?.let { action -> { onAction(action) } },
  )
}

@Composable
fun rememberAriaUnavailable(
  assistant: AiAssistant,
  status: AiAssistStatus?,
  onInstallHint: (String) -> Unit,
): FluidAskAriaUnavailable? {
  val context = LocalContext.current
  val language = fluidLanguage()
  val checkingNote = stringResource(R.string.aria_status_checking)
  val fallbackNote = stringResource(R.string.aria_status_unavailable)
  return ariaUnavailableFor(
    status = status,
    languageTag = language.tag,
    checkingNote = checkingNote,
    fallbackNote = fallbackNote,
  ) { action ->
    when (action) {
      AiAssistEntry.ActionInstall, AiAssistEntry.ActionUpdate -> {
        val intent = assistant.assistClient.installIntent()
        if (intent != null) {
          runCatching { context.startActivity(intent) }
            .onFailure { onInstallHint(AiAssistTexts.installHint(language.tag)) }
        } else {
          onInstallHint(AiAssistTexts.installHint(language.tag))
        }
      }
      AiAssistEntry.ActionOpen -> {
        assistant.assistClient.openIntent()?.let { runCatching { context.startActivity(it) } }
      }
    }
  }
}

/**
 * Superficie «Chiedi ad Aria» 4.0 (`FluidAskAria`) sopra la Home (D-01 PampAI-first):
 * - parla con PampAI tramite `AiAssistClient` (zero chiavi locali, zero stack BYOK);
 * - costruisce `AiAssistPage` al momento dell'invio, del «Riprova» e dell'apertura di «Cosa vede Aria»
 *   cosi' l'eta' dei dati e il riepilogo pioggia non sono mai congelati;
 * - controlla l'ambito `status.page` prima di includere la pagina o mostrare la pillola;
 * - gestisce il consenso di PampAI (`AiAssistConsent`) con `rememberSaveable` per sopravvivere alla
 *   ricreazione dell'Activity;
 * - sblocca un `pending` orfano dopo morte del processo ripristinando la bozza.
 */
@Composable
fun BoxScope.AriaAskOverlay(
  assistant: AiAssistant,
  ariaState: FluidAskAriaState,
  pageTitle: String?,
  pageProvider: () -> AiAssistPage?,
  backdrop: GlassBackdropState,
  bottomBarClearance: Dp = 70.dp,
  installHintText: String? = null,
  onDismissInstallHint: () -> Unit = {},
  /** R36 · FW-07: una frase per il foglio di «Aria e PampAI» (lo stesso di [installHintText]), da «Continua in PampAI». */
  onInstallHint: (String) -> Unit = {},
) {
  val intents = remember(assistant) { AriaAskIntents.of(assistant.assistClient) }
  AriaAskOverlayContent(
    session = assistant.session,
    preferences = assistant.preferences.preferences,
    intents = intents,
    ariaState = ariaState,
    pageTitle = pageTitle,
    pageProvider = pageProvider,
    backdrop = backdrop,
    bottomBarClearance = bottomBarClearance,
    installHintText = installHintText,
    onDismissInstallHint = onDismissInstallHint,
    onInstallHint = onInstallHint,
  )
}

/**
 * Le Activity di PampAI e di Pampa Store che la superficie apre, separate da `AiAssistClient` cosi' la superficie si
 * prova da sola (Robolectric) con una sessione finta.
 */
internal interface AriaAskIntents {
  fun installIntent(): Intent?
  fun openIntent(): Intent?
  fun openChatIntent(chatId: String): Intent?
  fun consentIntent(page: Boolean): Intent?

  companion object {
    fun of(client: AiAssistClient): AriaAskIntents = object : AriaAskIntents {
      override fun installIntent(): Intent? = client.installIntent()
      override fun openIntent(): Intent? = client.openIntent()
      override fun openChatIntent(chatId: String): Intent? = client.openChatIntent(chatId)
      override fun consentIntent(page: Boolean): Intent? = client.consentIntent(page = page)
    }
  }
}

/** La superficie vera, con le sue dipendenze esplicite: la sessione, le preferenze di Aria e le Activity da aprire. */
@Composable
internal fun BoxScope.AriaAskOverlayContent(
  session: AriaAssistSession,
  preferences: Flow<AriaPreferences>,
  intents: AriaAskIntents,
  ariaState: FluidAskAriaState,
  pageTitle: String?,
  pageProvider: () -> AiAssistPage?,
  backdrop: GlassBackdropState,
  bottomBarClearance: Dp = 70.dp,
  installHintText: String? = null,
  onDismissInstallHint: () -> Unit = {},
  onInstallHint: (String) -> Unit = {},
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val haptics = rememberFluidHaptics()
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val language: FluidLanguage = fluidLanguage()
  val latestPageProvider = rememberUpdatedState(pageProvider)

  val status by session.status.collectAsState()
  val turnSnapshot by session.turn.collectAsState()
  val consentPrompt by session.consentPrompt.collectAsState()
  val prefs by preferences.collectAsState(initial = AriaPreferences())

  val pageScopeAvailable = status?.page == true && status?.pageConsent != AiAssistConsentState.Denied
  var userPageOverride by rememberSaveable { mutableStateOf<Boolean?>(null) }
  val withPage = (userPageOverride ?: prefs.includePageByDefault) && pageScopeAvailable && pageTitle != null

  var showWhatAriaSees by remember { mutableStateOf(false) }
  var previewTick by remember { mutableIntStateOf(0) }
  var pendingConsentQuestion by rememberSaveable { mutableStateOf<String?>(null) }
  var pendingConsentIncludePage by rememberSaveable { mutableStateOf(false) }

  // Dopo una morte del processo, il Saver di FluidAskAriaState puo' ripristinare un `pending`
  // orfano mentre la sessione e' vuota: lo rilasciamo subito ripristinando la bozza.
  LaunchedEffect(session) {
    val orphan = ariaState.pending
    if (orphan != null && session.turn.value == null && !session.isActive) {
      ariaState.release(orphan.id, restoreDraft = true)
    }
  }

  // Aggiorna lo stato di PampAI a ogni ritorno in primo piano (es. dopo installazione o cambio chiave).
  LaunchedEffect(session, lifecycle) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      session.refreshStatus()
    }
  }

  // Finche' «Cosa vede Aria» e' aperto, ricalcola l'anteprima ogni minuto come la testata della Home.
  LaunchedEffect(showWhatAriaSees) {
    if (!showWhatAriaSees) return@LaunchedEffect
    previewTick++
    while (true) {
      delay(60_000L)
      previewTick++
    }
  }

  val consentLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.StartActivityForResult(),
  ) { result ->
    val question = pendingConsentQuestion
    val wantsPage = pendingConsentIncludePage
    pendingConsentQuestion = null
    pendingConsentIncludePage = false
    val answer = AiAssistConsent.resultOf(result.resultCode, result.data)
    scope.launch {
      val freshStatus = session.refreshStatus()
      if (answer?.page == AiAssistConsentState.Denied) {
        userPageOverride = false
      }
      if (question != null && answer?.app == AiAssistConsentState.Allowed) {
        val allowPage = wantsPage &&
          freshStatus.page &&
          answer.page != AiAssistConsentState.Denied
        val freshPage = if (allowPage) latestPageProvider.value() else null
        ariaState.draft = ""
        session.ask(UUID.randomUUID().toString(), question, freshPage, optimistic = true)
      }
    }
  }

  LaunchedEffect(consentPrompt) {
    val prompt = consentPrompt ?: return@LaunchedEffect
    session.consumeConsentPrompt(prompt.requestId)
    // Sblocca il campo e ripristina la bozza prima di aprire il foglio del consenso in PampAI.
    ariaState.release(prompt.requestId)
    if (ariaState.draft.isEmpty()) ariaState.draft = prompt.question
    val intent = intents.consentIntent(
      page = AiAssistError.NeedsPage in prompt.needs,
    )
    if (intent != null) {
      pendingConsentQuestion = prompt.question
      pendingConsentIncludePage = prompt.page != null
      runCatching { consentLauncher.launch(intent) }
        .onFailure {
          pendingConsentQuestion = null
          pendingConsentIncludePage = false
          session.showConsentFallback(prompt)
        }
    } else {
      session.showConsentFallback(prompt)
    }
  }

  // R36 · FW-07 · «Continua in PampAI»: la chat di testo si apre con StartActivityForResult, cosi' PampAI sa dal sistema
  // chi chiede (`AiAssistChatLink`); il risultato non serve.
  val chatLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.StartActivityForResult(),
  ) { }
  var continuing by remember { mutableStateOf(false) }
  val continueFailed = stringResource(R.string.aria_continue_failed)
  val continueOpening = stringResource(R.string.aria_continue_opening)
  // Il si' chiesto da PampAI per «Continua in PampAI»: dopo il si' si riprova lo stesso tocco.
  val continueAgain = remember { arrayOfNulls<() -> Unit>(1) }
  val consentForContinue = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.StartActivityForResult(),
  ) { result ->
    val answer = AiAssistConsent.resultOf(result.resultCode, result.data)
    scope.launch {
      session.refreshStatus()
      if (answer?.app == AiAssistConsentState.Allowed) continueAgain[0]?.invoke()
    }
  }
  val continueTap: () -> Unit = tap@{
    val snapshot = turnSnapshot ?: return@tap
    if (continuing) return@tap
    continuing = true
    // Il riscontro subito, poi la nota «Apro la conversazione in PampAI…» finche' si aspetta la chat.
    haptics.play(FluidHapticEvent.Confirm)
    scope.launch {
      try {
        // Passa solo la conversazione (la domanda e la risposta): niente pagina, strumenti, posto o coordinate.
        val result = session.continueInPampai(
          turnId = snapshot.id,
          language = language.tag,
          template = { question, answer -> context.getString(R.string.aria_continue_handoff, question, answer) },
        )
        val store = if (result is AriaContinueResult.Refused) intents.installIntent() else null
        when (val step = ariaContinueStep(result, storeAvailable = store != null, languageTag = language.tag)) {
          is AriaContinueStep.OpenChat -> {
            val chat = intents.openChatIntent(step.chatId)
            val opened = chat != null && runCatching { chatLauncher.launch(chat) }.isSuccess
            if (!opened) {
              // Una PampAI senza l'Activity di passaggio: si apre PampAI, dove la chat sta in «Dalle app».
              val home = intents.openIntent()
              if (home == null || runCatching { context.startActivity(home) }.isFailure) onInstallHint(continueFailed)
            }
          }
          AriaContinueStep.OpenStore ->
            if (store == null || runCatching { context.startActivity(store) }.isFailure) {
              onInstallHint(AiAssistTexts.installHint(language.tag))
            }
          AriaContinueStep.AskConsent -> {
            val consent = intents.consentIntent(page = false)
            if (consent == null || runCatching { consentForContinue.launch(consent) }.isFailure) {
              onInstallHint(AiAssistError(AiAssistError.ConsentRequired).message(language.tag))
            }
          }
          is AriaContinueStep.ShowNote -> onInstallHint(step.text)
          AriaContinueStep.Nothing -> Unit
        }
      } finally {
        continuing = false
      }
    }
  }
  SideEffect { continueAgain[0] = continueTap }
  val onContinue = ariaOnContinue(status, turnSnapshot, continueTap)

  val waitingConfirmLine = stringResource(R.string.aria_waiting_confirmation)
  val turn: FluidAskAriaTurn? = remember(turnSnapshot, language, context, waitingConfirmLine) {
    turnSnapshot?.let { snap ->
      AriaTurnMapper.toFluidTurn(snap, language.tag, waitingConfirmLine) { title, chars ->
        context.getString(R.string.aria_note_page_sent, title, chars)
      }
    }
  }

  val suggestions = listOf(
    stringResource(R.string.aria_suggestion_now),
    stringResource(R.string.aria_suggestion_rain),
    stringResource(R.string.aria_suggestion_tomorrow),
    stringResource(R.string.aria_suggestion_barometer),
  )

  FluidAskAria(
    state = ariaState,
    turn = ariaContinuingTurn(turn, continueOpening.takeIf { continuing }),
    backdrop = backdrop,
    modifier = Modifier.padding(bottom = if (ariaState.showsWhy) bottomBarClearance else 0.dp),
    onSend = { request ->
      val livePage = if (withPage) latestPageProvider.value() else null
      session.ask(
        id = request.id,
        question = request.text,
        page = livePage,
      )
    },
    onStop = { session.stop() },
    onRetry = {
      val livePage = if (withPage) latestPageProvider.value() else null
      session.retry(
        newId = UUID.randomUUID().toString(),
        page = livePage,
      )
    },
    onClose = { session.clear() },
    onNewChat = { session.clear() },
    suggestions = suggestions,
    onAdd = if (pageTitle != null && pageScopeAvailable) { { showWhatAriaSees = true } } else null,
    tray = if (pageTitle != null && pageScopeAvailable) {
      {
        FluidComposerPagePill(
          title = pageTitle,
          included = withPage,
          onIncludedChange = { userPageOverride = it },
          onShowContents = { showWhatAriaSees = true },
        )
      }
    } else {
      null
    },
    onCopy = {
      val text = turn?.answer.orEmpty()
      if (text.isNotBlank()) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("Aria", text))
        haptics.play(FluidHapticEvent.Confirm)
      }
    },
    // R36 · FW-07: le domande restano del protocollo 3 (strumenti e pagina); la capsula «PampAI ↗» c'e' solo con una
    // risposta finita e una PampAI che apre chat di testo per FluidWeather (ambito `chat`), e apre una chat nuova con la
    // sola conversazione. Con una PampAI vecchia o senza l'ambito resta nascosta, come prima.
    onContinue = onContinue,
    strings = FluidAskAriaStrings.of(language),
  )

  val livePreviewPage = remember(showWhatAriaSees, previewTick, pageTitle) {
    if (showWhatAriaSees) latestPageProvider.value() else null
  }
  if (pageTitle != null) {
    val numberFmt = remember(language) {
      NumberFormat.getIntegerInstance(if (language == FluidLanguage.Italian) Locale.ITALY else Locale.US)
    }
    FluidGlassSheet(
      visible = showWhatAriaSees && livePreviewPage != null,
      onDismissRequest = { showWhatAriaSees = false },
      detents = setOf(FluidSheetDetent.Medium),
      paneTitle = stringResource(R.string.aria_what_sees_title),
    ) {
      val sheetPage = livePreviewPage ?: return@FluidGlassSheet
      Column(
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Text(
          text = stringResource(R.string.aria_what_sees_title),
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
        )
        FluidListGroup {
          FluidToggleRow(
            title = stringResource(R.string.aria_what_sees_page_row, sheetPage.title),
            subtitle = stringResource(
              R.string.aria_what_sees_chars,
              numberFmt.format(sheetPage.length),
              numberFmt.format(AiAssistPage.MaxTotalChars),
            ),
            checked = withPage,
            enabled = pageScopeAvailable,
            onCheckedChange = { userPageOverride = it },
          )
        }
        val outline = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
        Text(
          text = if (withPage) sheetPage.preview() else stringResource(R.string.aria_what_sees_excluded),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, outline, ContinuousCornerShape(FluidRadius.Card))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        )
        FluidSectionFootnote(stringResource(R.string.aria_what_sees_footnote))
        FluidButton(
          text = stringResource(R.string.aria_what_sees_done),
          onClick = { showWhatAriaSees = false },
          style = FluidButtonStyle.Tinted,
          fillWidth = true,
        )
      }
    }
  }

  FluidGlassSheet(
    visible = installHintText != null,
    onDismissRequest = onDismissInstallHint,
    detents = setOf(FluidSheetDetent.Medium),
    paneTitle = stringResource(R.string.aria_settings_title),
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      Text(
        text = stringResource(R.string.aria_settings_title),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurface,
      )
      Text(
        text = installHintText.orEmpty(),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
      FluidButton(
        text = stringResource(R.string.aria_what_sees_done),
        onClick = onDismissInstallHint,
        style = FluidButtonStyle.Tinted,
        fillWidth = true,
      )
    }
  }
}
