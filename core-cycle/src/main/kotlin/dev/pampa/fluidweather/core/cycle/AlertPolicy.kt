package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.AppNotification
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.NotificationUrgency
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import java.time.ZoneId
import kotlin.math.abs

/** Tutto quello che la politica guarda: lo stato del mondo e la memoria di cio' che ha detto. */
data class AlertInputs(
  val nowMillis: Long,
  val zone: ZoneId,
  val settings: NotificationSettings,
  val ledger: NotificationLedger,
  val verdict: NowcastVerdict?,
  val fusedHours: List<FusedHour>,
  val officialAlerts: List<OfficialAlert>,
  /** Sta piovendo adesso, secondo cio' che si e' visto (quarto d'ora, radar). */
  val rainingNow: Boolean = false,
)

/** Mutazione pura e confrontabile per valore su [NotificationLedger], applicata solo a consegna riuscita. */
sealed interface LedgerMutation {
  fun apply(ledger: NotificationLedger): NotificationLedger

  data object None : LedgerMutation {
    override fun apply(ledger: NotificationLedger): NotificationLedger = ledger
  }

  data class PrecipitationOnset(
    val atMillis: Long,
    val clearNowcastActive: Boolean = false,
  ) : LedgerMutation {
    override fun apply(ledger: NotificationLedger): NotificationLedger = ledger.copy(
      precipitationOnsetMillis = atMillis,
      nowcastAlertActive = if (clearNowcastActive) false else ledger.nowcastAlertActive,
    )
  }

  data class PrecipitationEnd(val atMillis: Long) : LedgerMutation {
    override fun apply(ledger: NotificationLedger): NotificationLedger =
      ledger.copy(precipitationEndMillis = atMillis)
  }

  data class NowcastAlert(
    val atMillis: Long,
    val probability: Double,
  ) : LedgerMutation {
    override fun apply(ledger: NotificationLedger): NotificationLedger = ledger.copy(
      nowcastAlertAtMillis = atMillis,
      nowcastAlertProbability = probability,
      nowcastAlertActive = true,
    )
  }

  data class OfficialAlertSent(val id: String) : LedgerMutation {
    override fun apply(ledger: NotificationLedger): NotificationLedger = ledger.copy(
      officialAlertIds = (ledger.officialAlertIds + id)
        .takeLast(NotificationLedger.MAX_OFFICIAL_IDS),
    )
  }
}

/**
 * Una notifica pianificata insieme alla mutazione di [NotificationLedger] da applicare su consegna
 * riuscita, all'eventuale ritiro dell'allerta barometro condizionato alla consegna e a un eventuale
 * ripiego da consegnare solo se la notifica primaria viene rifiutata (es. canale Precipitazioni spento).
 */
data class PlannedNotification(
  val notification: AppNotification,
  val mutation: LedgerMutation = LedgerMutation.None,
  val cancelNowcastOnDeliver: Boolean = false,
  val fallbackOnUndelivered: PlannedNotification? = null,
) {
  fun applyToLedger(ledger: NotificationLedger): NotificationLedger = mutation.apply(ledger)
}

/** Cosa consegnare, cosa ritirare, e la memoria aggiornata da scrivere. */
data class AlertDecision(
  val notifications: List<AppNotification>,
  /** L'allerta del barometro e' rientrata incondizionatamente: la notifica in tendina va tolta. */
  val cancelNowcastAlert: Boolean,
  /** Proiezione del ledger se tutte le [notifications] vengono consegnate con successo. */
  val ledger: NotificationLedger,
  /** Ledger dopo i soli rientri/cancellazioni incondizionate (prima della consegna delle notifiche). */
  val baseLedger: NotificationLedger = ledger,
  /** Notifiche pianificate con aggiornamento ledger condizionato a `deliver() == true`. */
  val planned: List<PlannedNotification> = notifications.map { PlannedNotification(it) },
)

/**
 * La politica delle notifiche: pura, deterministica, con la memoria esplicita. Le parole le
 * porta [NotificationTexts] (fase 17): qui si decide, non si scrive. Decide per tre
 * dei quattro canali (il riepilogo ha il suo orologio, vedi [DailySummary]) e rispetta le
 * impostazioni PRIMA di guardare i dati: un canale spento non produce niente, nemmeno memoria.
 *
 * Le regole anti-rumore, tutte dichiarate:
 *  - allerta del barometro: solo al livello ALLERTA (decisione 2026-09-02); si ripete solo se
 *    sono passate [NOWCAST_REPEAT_MILLIS] o se la probabilita' e' salita di [NOWCAST_ESCALATION];
 *    quando il livello rientra, la notifica si ritira. E tace del tutto in due casi: quando sta
 *    gia' piovendo — annunciare pioggia a chi la sta prendendo e' rumore, non un servizio — e
 *    quando la notifica di inizio precipitazione ha gia' detto (o sta annunciando in questo stesso
 *    giro!) la stessa cosa per lo stesso periodo, con in piu' l'ora esatta che il barometro non sa;
 *  - inizio/fine precipitazione: un evento si annuncia una volta; un altro evento e' tale se
 *    dista piu' di [EVENT_DISTINCT_MILLIS] da quello gia' annunciato;
 *  - allerte ufficiali: ogni identificativo una volta sola, al massimo [MAX_OFFICIAL_PER_ROUND]
 *    per giro (le altre al giro dopo: non e' un bollettino, e' una tendina).
 */
object AlertPolicy {

  const val NOWCAST_REPEAT_MILLIS: Long = 3 * 3_600_000L
  const val NOWCAST_ESCALATION: Double = 0.20
  const val EVENT_DISTINCT_MILLIS: Long = 2 * 3_600_000L

  /** L'orizzonte del verdetto: oltre le sei ore le due notifiche non parlano piu' della stessa cosa. */
  const val NOWCAST_HORIZON_MILLIS: Long = 6 * 3_600_000L
  const val MAX_OFFICIAL_PER_ROUND: Int = 3

  const val NOWCAST_ID = 100
  const val PRECIPITATION_ID = 200
  const val OFFICIAL_ID_BASE = 300
  const val SUMMARY_ID = 400

  /** Il canale delle precipitazioni ha gia' consegnato l'inizio di questa pioggia entro l'orizzonte? */
  private fun alreadyAnnouncedPreviously(inputs: AlertInputs): Boolean {
    if (!inputs.settings.precipitation) return false
    val horizonEnd = inputs.nowMillis + NOWCAST_HORIZON_MILLIS
    val knownOnset = inputs.ledger.precipitationOnsetMillis
    return knownOnset != null && knownOnset in inputs.nowMillis..horizonEnd
  }

  fun decide(inputs: AlertInputs, texts: NotificationTexts): AlertDecision {
    val planned = mutableListOf<PlannedNotification>()
    var baseLedger = inputs.ledger
    var cancelNowcast = false

    // ------------------------------------------------------ 1) inizio/fine precipitazione
    // Valutata PRIMA dell'allerta del barometro (deduplica unificata pre-invio): se l'inizio
    // pioggia con ora esatta parte in questo stesso giro E viene davvero consegnato, sostituisce
    // l'allerta barometro generica; se invece la consegna fallisce (es. canale Precipitazioni
    // disattivato in Android), il ripiego barometro viene consegnato al suo posto.
    var scheduledOnsetIndex: Int? = null
    var scheduledOnsetAtMillis: Long? = null
    if (inputs.settings.precipitation) {
      val transition = PrecipitationTransitions.next(inputs.fusedHours, inputs.nowMillis)
      if (transition != null) {
        val already = when (transition.kind) {
          TransitionKind.ONSET -> inputs.ledger.precipitationOnsetMillis
          TransitionKind.END -> inputs.ledger.precipitationEndMillis
        }
        val isNewEvent = already == null || abs(transition.atMillis - already) > EVENT_DISTINCT_MILLIS
        if (isNewEvent) {
          val time = texts.time(transition.atMillis, inputs.zone)
          val notification = when (transition.kind) {
            TransitionKind.ONSET -> AppNotification(
              channel = NotificationChannelKind.PRECIPITATION,
              id = PRECIPITATION_ID,
              title = texts.onsetTitle(transition.weatherKind),
              text = texts.onsetText(time),
              urgency = NotificationUrgency.WATCH,
            )
            TransitionKind.END -> AppNotification(
              channel = NotificationChannelKind.PRECIPITATION,
              id = PRECIPITATION_ID,
              title = texts.endTitle(transition.weatherKind),
              text = texts.endText(time),
              urgency = NotificationUrgency.CLEAR,
            )
          }
          val mutation = when (transition.kind) {
            TransitionKind.ONSET -> {
              scheduledOnsetIndex = planned.size
              scheduledOnsetAtMillis = transition.atMillis
              LedgerMutation.PrecipitationOnset(transition.atMillis)
            }
            TransitionKind.END -> LedgerMutation.PrecipitationEnd(transition.atMillis)
          }
          planned += PlannedNotification(notification = notification, mutation = mutation)
        }
      }
    }

    // ------------------------------------------------------------- 2) allerta del barometro
    val verdict = inputs.verdict
    if (inputs.settings.nowcastAlert) {
      val horizonEnd = inputs.nowMillis + NOWCAST_HORIZON_MILLIS
      val sameRoundOnsetCoversHorizon = scheduledOnsetIndex != null &&
        scheduledOnsetAtMillis != null &&
        scheduledOnsetAtMillis!! in inputs.nowMillis..horizonEnd
      if (verdict != null &&
        verdict.level == AlertLevel.ALLERTA &&
        !inputs.rainingNow &&
        !alreadyAnnouncedPreviously(inputs)
      ) {
        val strongest = verdict.windows.maxByOrNull { it.probability }
        val nowcastPlan = if (strongest != null) {
          val lastAt = inputs.ledger.nowcastAlertAtMillis
          val lastProbability = inputs.ledger.nowcastAlertProbability ?: 0.0
          val due = lastAt == null ||
            inputs.nowMillis - lastAt >= NOWCAST_REPEAT_MILLIS ||
            strongest.probability >= lastProbability + NOWCAST_ESCALATION
          if (due) {
            val factors = strongest.topFactors.take(2).joinToString(", ") { factor ->
              texts.factorLabel(factor.name) + if (factor.contribution > 0) " ▲" else " ▼"
            }
            val notification = AppNotification(
              channel = NotificationChannelKind.NOWCAST_ALERT,
              id = NOWCAST_ID,
              title = texts.nowcastTitle(),
              text = texts.nowcastText(strongest.window, (strongest.probability * 100).toInt()),
              bigText = texts.nowcastBigText(
                window = strongest.window,
                probabilityPercent = (strongest.probability * 100).toInt(),
                lowPercent = (strongest.probabilityLow * 100).toInt(),
                highPercent = (strongest.probabilityHigh * 100).toInt(),
                factors = factors.takeIf { it.isNotBlank() },
              ),
              urgency = NotificationUrgency.ALARM,
            )
            PlannedNotification(
              notification = notification,
              mutation = LedgerMutation.NowcastAlert(inputs.nowMillis, strongest.probability),
            )
          } else {
            null
          }
        } else {
          null
        }
        if (sameRoundOnsetCoversHorizon) {
          val idx = scheduledOnsetIndex!!
          val onsetItem = planned[idx]
          val clearActive = inputs.ledger.nowcastAlertActive
          planned[idx] = onsetItem.copy(
            mutation = LedgerMutation.PrecipitationOnset(
              atMillis = scheduledOnsetAtMillis!!,
              clearNowcastActive = clearActive,
            ),
            cancelNowcastOnDeliver = clearActive,
            fallbackOnUndelivered = nowcastPlan,
          )
        } else if (nowcastPlan != null) {
          planned += nowcastPlan
        }
      } else if (inputs.ledger.nowcastAlertActive) {
        cancelNowcast = true
        baseLedger = baseLedger.copy(nowcastAlertActive = false)
      }
    }

    // ------------------------------------------------------------------ 3) allerte ufficiali
    if (inputs.settings.officialAlerts) {
      val fresh = inputs.officialAlerts
        .filter { it.isActive(inputs.nowMillis) && it.id !in inputs.ledger.officialAlertIds }
        .distinctBy { it.id }
      fresh.take(MAX_OFFICIAL_PER_ROUND).forEach { alert ->
        val notification = AppNotification(
          channel = NotificationChannelKind.OFFICIAL_ALERTS,
          id = OFFICIAL_ID_BASE + (alert.id.hashCode() and 0xFFFF),
          title = alert.event,
          text = alert.headline ?: alert.areaDescription ?: alert.source.label,
          bigText = buildString {
            alert.headline?.let { append(it).append("\n\n") }
            alert.description?.let { append(it).append("\n\n") }
            alert.instruction?.let { append(it).append("\n\n") }
            alert.areaDescription?.let { append(texts.officialArea()).append(it).append("\n") }
            append(texts.officialSource()).append(alert.source.label)
            alert.sender?.let { append(" · ").append(it) }
            append(texts.officialVerbatim())
          },
          urgency = NotificationUrgency.ALARM,
        )
        planned += PlannedNotification(
          notification = notification,
          mutation = LedgerMutation.OfficialAlertSent(alert.id),
        )
      }
    }

    val projectedLedger = planned.fold(baseLedger) { acc, item -> item.applyToLedger(acc) }
    return AlertDecision(
      notifications = planned.map { it.notification },
      cancelNowcastAlert = cancelNowcast,
      ledger = projectedLedger,
      baseLedger = baseLedger,
      planned = planned,
    )
  }
}
