package dev.pampa.fluidweather.feature.report

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import dev.antigravity.fluidengine.ui.fluid.ContinuousCornerShape
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContainer
import dev.antigravity.fluidengine.ui.fluid.FluidHairline
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.FluidRadius
import dev.antigravity.fluidengine.ui.fluid.FluidSheetDetent
import dev.antigravity.fluidengine.ui.fluid.FluidSweepHost
import dev.antigravity.fluidengine.ui.fluid.FluidSweepPalette
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.fluidPressable
import dev.antigravity.fluidengine.ui.fluid.fluidSweepOrigin
import dev.antigravity.fluidengine.ui.fluid.icons.Cloud
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.WbSunny
import dev.antigravity.fluidengine.ui.fluid.rememberFluidSweepController
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.antigravity.fluidengine.ui.tutorial.fluidTutorialAnchor
import dev.pampa.fluidweather.core.data.ObservationRepository
import dev.pampa.fluidweather.core.model.Observation
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.sensor.LocationProvider
import dev.pampa.fluidweather.core.sensor.LocationSnapshot
import dev.pampa.fluidweather.core.sensor.PhoneGeocoder
import dev.pampa.fluidweather.core.ui.AnimatedObservedConditionIcon
import dev.pampa.fluidweather.core.ui.BlackSheet
import dev.pampa.fluidweather.core.ui.BlackSheetMargin
import dev.pampa.fluidweather.core.ui.BlackSheetNote
import dev.pampa.fluidweather.core.ui.BlackSheetSectionTitle
import dev.pampa.fluidweather.core.ui.Celestial
import dev.pampa.fluidweather.core.ui.GlassAction
import dev.pampa.fluidweather.core.ui.GlassActionRow
import dev.pampa.fluidweather.core.ui.SideOrBelow
import dev.pampa.fluidweather.core.ui.TutorialScreen
import dev.pampa.fluidweather.core.ui.TutorialSlot
import dev.pampa.fluidweather.core.ui.WordGrid
import dev.pampa.fluidweather.core.ui.icons.AcUnit
import dev.pampa.fluidweather.core.ui.icons.FilterDrama
import dev.pampa.fluidweather.core.ui.icons.Grain
import dev.pampa.fluidweather.core.ui.icons.Hail
import dev.pampa.fluidweather.core.ui.icons.PartlyCloudyDay
import dev.pampa.fluidweather.core.ui.icons.Thunderstorm
import dev.pampa.fluidweather.core.ui.icons.Umbrella
import dev.pampa.fluidweather.core.ui.icons.WaterDrop
import dev.pampa.fluidweather.core.ui.shrinksOutOfSight
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.labelRes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZoneId

/** Tutto quello che la segnalazione tocca; lo costruisce :app dal suo grafo. */
class ReportDependencies(
  val observations: ObservationRepository,
  val locationProvider: LocationProvider,
  /** Dove finisce il salvataggio di una segnalazione gia' inviata: sopravvive al foglio, che intanto si puo' chiudere. */
  val saveScope: CoroutineScope,
)

private val White = Color.White
private val Dim = Color.White.copy(alpha = 0.7f)
private val Faint = Color.White.copy(alpha = 0.5f)
private val ConditionShape = ContinuousCornerShape(FluidRadius.Group)
private const val SubmitOriginKey = "report_submit"
internal const val ReportActionsTag = "report_actions"
private const val RECENT = 5

/** L'icona della conferma grande. */
private val LargeIcon = 96.dp

/** Una segnalazione partita: [row] e' la riga in archivio, o null se non si e' salvata. */
private class Sending(val condition: ObservedCondition, val row: Deferred<Observation?>)

/**
 * La segnalazione partita e non ancora salvata. Vive fuori dal foglio: rifatto a meta' da una rotazione, o chiuso e riaperto, il
 * foglio nuovo la ritrova, dice com'e' andata e non ne manda un'altra.
 */
@Volatile private var sending: Sending? = null

private enum class Failure(val text: Int) { SEND(R.string.report_failed), UNDO(R.string.report_undo_failed) }

private data class ReportPlace(
  val fix: LocationSnapshot?,
  val name: String?,
  val wipeGeneration: Long? = null,
  val permitted: Boolean = true,
)

/**
 * "Che tempo fa da te adesso?" in due tocchi (fase 14): una condizione, poi Segnala. L'osservazione
 * e' geolocalizzata e con orario, entra in archivio e da li' nella verifica come verita' di
 * riferimento (chi ha guardato fuori sa se piove) e nella calibrazione (fase 16). Foglio di vetro
 * liquido 4.0 dal basso con onda `FluidSweep` all'invio.
 */
/** Tiene traccia della sessione d'apertura senza fotogramma vuoto ne' doppia animazione. */
private class ReportSession(var wasOpen: Boolean = false, var id: Int = 0) {
  companion object {
    val Saver = listSaver<ReportSession, Any>(
      save = { listOf(it.wasOpen, it.id) },
      restore = { ReportSession(it[0] as Boolean, it[1] as Int) },
    )
  }
}

/** La segnalazione appena mandata resta sullo schermo anche dopo una rotazione: senza, il foglio richiederebbe da capo. */
private val SentSaver = listSaver<Observation?, Any?>(
  save = { sent -> sent?.let { listOf(it.id, it.timestampMillis, it.condition, it.latitude, it.longitude, it.placeName) }.orEmpty() },
  restore = { saved ->
    if (saved.isEmpty()) null else Observation(
      id = saved[0] as Long,
      timestampMillis = saved[1] as Long,
      condition = saved[2] as ObservedCondition,
      latitude = saved[3] as Double?,
      longitude = saved[4] as Double?,
      placeName = saved[5] as String?,
    )
  },
)

@Composable
fun ReportSheet(
  open: Boolean,
  deps: ReportDependencies,
  onDismiss: () -> Unit,
  onDetentChange: (FluidSheetDetent) -> Unit = {},
) {
  val session = rememberSaveable(saver = ReportSession.Saver) { ReportSession() }
  if (open && !session.wasOpen) session.id++
  session.wasOpen = open
  BlackSheet(
    title = stringResource(R.string.report_title),
    visible = open,
    onDetentChange = onDetentChange,
    onDismiss = onDismiss,
  ) {
    if (session.id > 0) {
      key(session.id) {
        ReportContent(deps)
      }
    }
  }
}

private suspend fun locate(deps: ReportDependencies): ReportPlace {
  val gen = deps.observations.snapshotWipeGeneration()
  val permitted = deps.locationProvider.hasPermission()
  // L'osservazione vale come verita' del posto: una posizione di ore fa e' un altro posto.
  val here = if (permitted) {
    deps.locationProvider.snapshot(observedWipeGeneration = gen)?.takeIf { it.isFreshAt(System.currentTimeMillis()) }
  } else {
    null
  }
  return ReportPlace(here, null, wipeGeneration = gen, permitted = permitted)
}

@Composable
internal fun ReportContent(deps: ReportDependencies) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val sweep = rememberFluidSweepController()
  val recent by deps.observations.recent(RECENT).collectAsState(initial = emptyList())
  // La segnalazione che questo foglio segue: la sua, o quella partita da un foglio gia' chiuso.
  var followed by remember { mutableStateOf(sending) }
  var selected by rememberSaveable { mutableStateOf(followed?.condition) }
  var sent by rememberSaveable(stateSaver = SentSaver) { mutableStateOf<Observation?>(null) }
  var submitting by rememberSaveable { mutableStateOf(followed != null) }
  // L'ultima riga che c'era prima di premere: se il processo muore durante l'invio, quella nuova si riconosce da qui.
  var lastRow by rememberSaveable { mutableStateOf<Long?>(null) }
  // Chi ha premuto e' questo foglio: l'onda parte da qui. Dopo una rotazione c'e' solo da dire com'e' andata.
  var pressedHere by remember { mutableStateOf(false) }
  // Il posto della domanda, che la conferma prende quando la segnalazione e' partita.
  val room = remember { AskRoom() }
  // La scrittura che non e' riuscita, detta sotto il tasto che la ripete.
  var failure by rememberSaveable { mutableStateOf<Failure?>(null) }
  // La ricerca del posto non e' del foglio: chi ha gia' premuto «Segnala» lo puo' chiudere, e la segnalazione si salva.
  var lookup by remember { mutableStateOf(deps.saveScope.async { locate(deps) }) }
  DisposableEffect(lookup) {
    val current = lookup
    onDispose { if (!submitting) current.cancel() }
  }
  val place by produceState<ReportPlace?>(initialValue = null, lookup) {
    value = null
    val here = lookup.await()
    value = here
    if (here.fix != null) {
      val name = reverseGeocode(context, here.fix.latitude, here.fix.longitude)
      if (name != null) value = here.copy(name = name)
    }
  }
  val haptics = rememberFluidHaptics()

  fun checkPosition() {
    // All'invio si aspetta la ricerca gia' partita, anche quella di «Un'altra».
    if (!lookup.isCompleted) return
    val current = place ?: return
    val permitted = deps.locationProvider.hasPermission()
    if (permitted != current.permitted || (permitted && current.fix?.isFreshAt(System.currentTimeMillis()) != true)) {
      lookup = deps.saveScope.async { locate(deps) }
    }
  }

  fun submit() {
    if (submitting) return
    val condition = selected ?: return
    submitting = true
    pressedHere = true
    failure = null
    lastRow = null
    checkPosition()
    val search = lookup
    val row = deps.saveScope.async(start = CoroutineStart.LAZY) {
      try {
        // L'elenco sullo schermo potrebbe non essere ancora arrivato.
        val before = deps.observations.maxId()
        withContext(Dispatchers.Main.immediate) { lastRow = before }
        // Si aspetta la posizione (dieci secondi al massimo): senza, l'osservazione non serve a verificare niente.
        val here = search.await()
        val now = System.currentTimeMillis()
        val fix = here.fix?.takeIf { deps.locationProvider.hasPermission() && it.isFreshAt(now) }
        deps.observations.recordIfUnchanged(
          condition = condition,
          timestampMillis = now,
          latitude = fix?.latitude,
          longitude = fix?.longitude,
          placeName = place?.takeIf { fix != null && it.fix == fix }?.name,
          expectedWipeGeneration = here.wipeGeneration ?: deps.observations.snapshotWipeGeneration(),
        )?.also { sending = null }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      }
    }
    followed = Sending(condition, row).also { sending = it }
    row.start()
  }

  LaunchedEffect(submitting) {
    if (!submitting) return@LaunchedEffect
    val attempt = followed
    // Se l'invio ha risposto null e' fallito. Solo senza l'invio in memoria si cerca la riga.
    val recorded = when {
      attempt != null -> attempt.row.await()
      sent != null -> sent
      else -> lastRow?.let { before ->
        try {
          deps.observations.recent(RECENT).first().firstOrNull { it.id > before && it.condition == selected }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          null
        }
      }
    }
    // Se il telefono gira durante l'onda l'esito e' gia' noto, anche prima della conferma.
    sent = recorded
    sending = null
    fun settle() {
      if (recorded != null) room.look()
      submitting = false
    }
    when {
      recorded == null -> {
        settle()
        failure = Failure.SEND
        // Se nel frattempo i dati sono stati cancellati, la posizione letta prima non vale piu': il prossimo tentativo la rilegge.
        lookup = deps.saveScope.async { locate(deps) }
        haptics.play(FluidHapticEvent.Error)
      }
      pressedHere -> {
        // Il tasto resta in scena durante il micro-affondo e il lancio dell'onda: il passaggio alla
        // conferma scatta a meta' onda (`onMidpoint`), anche con reducedMotion. Un foglio smontato in quell'istante non tocca
        // piu' lo stato: com'e' andata lo dice quello nuovo.
        sweep.triggerFromButton(key = SubmitOriginKey, palette = FluidSweepPalette.Emerald, onMidpoint = { if (scope.isActive) settle() })
        haptics.play(FluidHapticEvent.Confirm)
      }
      else -> settle()
    }
  }

  fun undo(observation: Observation) {
    scope.launch {
      try {
        deps.observations.delete(observation.id)
        failure = null
        sent = null
        selected = null
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        failure = Failure.UNDO
        haptics.play(FluidHapticEvent.Error)
      }
    }
  }

  // L'apertura curata: le tessere si materializzano in sequenza, non tutte in un colpo.
  var revealed by remember { mutableIntStateOf(0) }
  LaunchedEffect(Unit) {
    while (revealed < ObservedCondition.entries.size) {
      delay(40)
      revealed++
    }
  }

  // Le icone si muovono con l'orologio della Home, che apre questo foglio: fermo quando il telefono risparmia.
  FluidSweepHost(
    controller = sweep,
    enablePageLean = false,
    hostBackground = Color.Transparent,
    modifier = Modifier.fillMaxWidth().overSheetMargins(),
  ) {
    Column(Modifier.fillMaxWidth().padding(horizontal = BlackSheetMargin)) {
      val done = if (submitting) null else sent
      if (done != null) Confirmation(done, room) else Column(Modifier.fillMaxWidth().onGloballyPositioned { room.asked = it }) {
        Text(
          stringResource(R.string.report_question),
          style = MaterialTheme.typography.headlineSmall,
          color = White,
        )
        Text(
          when {
            place == null -> stringResource(R.string.report_locating)
            place?.name != null -> "${place!!.name} · ${fmtTime(System.currentTimeMillis())}"
            place?.fix != null -> stringResource(R.string.report_phone_position, fmtTime(System.currentTimeMillis()))
            place?.permitted == true -> stringResource(R.string.report_no_fix)
            else -> stringResource(R.string.report_no_position)
          },
          style = MaterialTheme.typography.bodyMedium,
          color = Dim,
          modifier = Modifier.padding(top = 2.dp, bottom = 14.dp),
        )

        TutorialSlot(screen = TutorialScreen.REPORT)
        val night = isNight(System.currentTimeMillis(), place?.fix?.latitude, place?.fix?.longitude)
        WordGrid(most = 3, modifier = Modifier.fillMaxWidth().selectableGroup()) {
          ObservedCondition.entries.forEachIndexed { index, condition ->
            ConditionTile(
              condition = condition,
              night = night,
              selected = condition == selected,
              visible = index < revealed,
              onClick = {
                if (!submitting) {
                  selected = condition
                  failure = null
                }
              },
              modifier = if (index == 0) Modifier.fluidTutorialAnchor("report_conditions") else Modifier,
            )
          }
        }
        Spacer(Modifier.height(10.dp))
      }

      // Un vetro solo per tutta la pagina: «Segnala» resta lui, si apre in «Un'altra» e «Annulla» quando la segnalazione
      // e' partita, e torna uno. Per questo il tasto sta fuori dai due rami. L'onda parte dal contenitore: scala lui, non
      // il contenuto di un vetro che disegna lui.
      Spacer(Modifier.height(6.dp))
      Column(Modifier.fillMaxWidth().shrinksOutOfSight()) {
        FluidGlassContainer(Modifier.fillMaxWidth().fluidSweepOrigin(sweep, key = SubmitOriginKey).testTag(ReportActionsTag)) {
          GlassActionRow(
            primary = if (done != null) {
              GlassAction(stringResource(R.string.report_another)) {
                checkPosition()
                sent = null
                selected = null
                failure = null
              }
            } else {
              GlassAction(
                label = when {
                  failure != null -> stringResource(R.string.common_retry)
                  else -> selected?.let { stringResource(R.string.report_submit, stringResource(it.labelRes())) }
                    ?: stringResource(R.string.report_pick)
                },
                enabled = selected != null,
                loading = submitting,
                onClick = ::submit,
              )
            },
            secondary = done?.let { observation -> GlassAction(stringResource(R.string.report_undo)) { undo(observation) } },
            grip = FluidPressGrip.YieldsToScroll,
            modifier = Modifier.fillMaxWidth(),
          )
        }
        // Fa parte della conferma anche se sta sotto i tasti: TalkBack lo dice dopo di lei.
        val failed = failure
        Box(Modifier.semantics(mergeDescendants = true) { if (done != null || failed != null) liveRegion = LiveRegionMode.Polite }) {
          if (failed != null) {
            Text(stringResource(failed.text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
          } else BlackSheetNote(
            stringResource(
              when {
                done == null -> R.string.report_present_only
                done.latitude == null -> R.string.report_saved_without_place
                else -> R.string.report_thanks
              },
            ),
          )
        }

        if (recent.isNotEmpty()) {
          BlackSheetSectionTitle(stringResource(R.string.report_recent))
          recent.forEachIndexed { index, observation ->
            if (index > 0) FluidHairline()
            Row(
              verticalAlignment = Alignment.CenterVertically,
              modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            ) {
              AnimatedObservedConditionIcon(
                observation.condition,
                size = 24.dp,
                night = isNight(observation.timestampMillis, observation.latitude, observation.longitude),
                animated = false,
              )
              Spacer(Modifier.width(10.dp))
              SideOrBelow(
                start = { Text(stringResource(observation.condition.labelRes()), style = MaterialTheme.typography.bodyMedium, color = White) },
                end = {
                  Text(
                    fmtDayTime(observation.timestampMillis) + (observation.placeName?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = Faint,
                  )
                },
                modifier = Modifier.weight(1f),
              )
            }
          }
        }
      }
    }
  }
}

/**
 * FW-35 · L'onda dell'engine, dove legge fuori dal suo contenitore, ripete l'ultimo punto che ha dentro: le caselle, che ne
 * toccavano il bordo, si allungavano in strisce fino al lato del foglio. Qui il contenitore arriva anche lui a quel lato, e sul
 * suo bordo non c'e' niente da ripetere.
 */
private fun Modifier.overSheetMargins() = layout { measurable, constraints ->
  val margin = BlackSheetMargin.roundToPx()
  val wide = measurable.measure(constraints.offset(horizontal = 2 * margin))
  layout(wide.width - 2 * margin, wide.height) { wide.place(-margin, 0) }
}

/** Il posto della domanda: quanto e' grande, e quanto ne e' scorso fuori vista in cima. */
private class AskRoom {
  var asked: LayoutCoordinates? = null
  var width = 0
    private set
  var height = 0
    private set
  var hidden = 0
    private set

  /** Si guarda una volta, quando la conferma sta per arrivare: se seguisse lo scorrimento, si muoverebbe sotto gli occhi. */
  fun look() {
    val from = asked?.takeIf { it.isAttached } ?: return
    width = from.size.width
    height = from.size.height
    val seen = from.boundsInRoot()
    hidden = if (seen.height > 0f) (seen.top - from.positionInRoot().y).toInt().coerceIn(0, height) else height
  }
}

/**
 * La segnalazione e' partita. Prende il posto della domanda **e la sua altezza**: i tasti sotto restano dov'e' il dito e si
 * aprono li'. Se salissero con la pagina, per il contenitore del vetro sarebbero fermi e il morph partirebbe dal posto sbagliato.
 * Quel posto e' quasi tutto il foglio: dove la conferma grande ci sta, sta in mezzo a quello che se ne vede; in una finestra
 * bassa, o dopo una rotazione, resta piccola accanto ai tasti.
 */
@Composable
private fun Confirmation(done: Observation, room: AskRoom) {
  val said = stringResource(R.string.report_done)
  val name = stringResource(done.condition.labelRes())
  val whenAndWhere = listOfNotNull(
    fmtTime(done.timestampMillis),
    if (done.latitude == null) stringResource(R.string.report_without_place) else done.placeName,
  ).joinToString(" · ")
  val night = isNight(done.timestampMillis, done.latitude, done.longitude)
  val density = LocalDensity.current
  val type = MaterialTheme.typography
  val measurer = rememberTextMeasurer()
  val large = remember(done, density, type) {
    fun tall(text: String, style: TextStyle) = measurer.measure(text, style, constraints = Constraints(maxWidth = room.width), density = density).size.height
    val needs = with(density) { (LargeIcon + 18.dp + 6.dp + 4.dp + 40.dp).roundToPx() } +
      tall(said.uppercase(), type.labelLarge) + tall(name, type.headlineMedium) + tall(whenAndWhere, type.bodyLarge)
    room.width > 0 && needs <= room.height - room.hidden
  }
  Box(
    contentAlignment = if (large) Alignment.Center else Alignment.BottomStart,
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = with(density) { room.height.toDp() })
      .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
      .padding(top = with(density) { if (large) room.hidden.toDp() else 0.dp }),
  ) {
    if (large) Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
      AnimatedObservedConditionIcon(done.condition, size = LargeIcon, night = night)
      Spacer(Modifier.height(18.dp))
      Text(said.uppercase(), style = type.labelLarge, color = Dim, textAlign = TextAlign.Center)
      Text(name, style = type.headlineMedium, color = White, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp, bottom = 4.dp))
      Text(whenAndWhere, style = type.bodyLarge, color = Dim, textAlign = TextAlign.Center)
    } else Column(Modifier.fillMaxWidth()) {
      BlackSheetSectionTitle(said, heading = false)
      Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 10.dp)) {
        AnimatedObservedConditionIcon(done.condition, size = 48.dp, night = night)
        Spacer(Modifier.width(14.dp))
        Column {
          Text(name, style = type.titleLarge, color = White)
          Text(whenAndWhere, style = type.bodyMedium, color = Dim)
        }
      }
    }
  }
}

@Composable
private fun ConditionTile(
  condition: ObservedCondition,
  night: Boolean,
  selected: Boolean,
  visible: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val presence = remember { Animatable(0f) }
  val reducedMotion = LocalFluidMotionPolicy.current.reducedMotion
  LaunchedEffect(visible, reducedMotion) {
    if (visible) {
      if (reducedMotion) {
        presence.snapTo(1f)
      } else {
        presence.animateTo(1f, FluidMotion.tuned(dampingRatio = 0.7f, stiffness = FluidMotion.ResponseSnappy))
      }
    }
  }
  val background = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.24f) else White.copy(alpha = 0.07f)
  val borderColor = if (selected) MaterialTheme.colorScheme.primary else White.copy(alpha = 0.10f)
  Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    modifier = modifier
      .defaultMinSize(minHeight = 84.dp)
      .graphicsLayer {
        val p = presence.value
        alpha = p
        scaleX = 0.85f + 0.15f * p
        scaleY = 0.85f + 0.15f * p
      }
      .semantics { this.selected = selected }
      .fluidPressable(onClick = onClick, role = Role.RadioButton, focusShape = ConditionShape, grip = FluidPressGrip.YieldsToScroll)
      .clip(ConditionShape)
      .background(background, ConditionShape)
      .border(if (selected) 1.5.dp else 0.75.dp, borderColor, ConditionShape)
      .padding(vertical = 12.dp, horizontal = 6.dp),
  ) {
    AnimatedObservedConditionIcon(
      condition = condition,
      size = 34.dp,
      night = night,
    )
    Spacer(Modifier.height(6.dp))
    Text(
      stringResource(condition.labelRes()),
      style = MaterialTheme.typography.labelMedium.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
      color = if (selected) White else White.copy(alpha = 0.85f),
      textAlign = TextAlign.Center,
    )
  }
}

internal fun conditionIcon(condition: ObservedCondition): ImageVector = when (condition) {
  ObservedCondition.CLEAR -> FluidIcons.WbSunny
  ObservedCondition.PARTLY_CLOUDY -> FluidIcons.PartlyCloudyDay
  ObservedCondition.CLOUDY -> FluidIcons.Cloud
  ObservedCondition.FOG -> FluidIcons.FilterDrama
  ObservedCondition.DRIZZLE -> FluidIcons.Grain
  ObservedCondition.RAIN -> FluidIcons.WaterDrop
  ObservedCondition.HEAVY_RAIN -> FluidIcons.Umbrella
  ObservedCondition.THUNDERSTORM -> FluidIcons.Thunderstorm
  ObservedCondition.SNOW -> FluidIcons.AcUnit
  ObservedCondition.HAIL -> FluidIcons.Hail
}

/** Di notte il sereno osservato ha la luna, come nella previsione: la stessa regola del cielo ([Celestial.sunUp]). */
internal fun isNight(at: Long, latitude: Double?, longitude: Double?): Boolean = !Celestial.sunUp(at, latitude, longitude, ZoneId.systemDefault())

private fun fmtTime(millis: Long): String = TimeFormats.time(millis, ZoneId.systemDefault())

private fun fmtDayTime(millis: Long): String = TimeFormats.dayTime(millis, ZoneId.systemDefault())

private suspend fun reverseGeocode(context: Context, latitude: Double, longitude: Double): String? =
  withContext(Dispatchers.IO) { runCatching { PhoneGeocoder.placeName(context, latitude, longitude) }.getOrNull() }
