package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.AppNotification
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.NotificationActionSpec
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.NotificationSettings
import dev.pampa.fluidweather.core.model.NotificationUrgency
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialLineageMark
import dev.pampa.fluidweather.core.model.OnsetNotice
import dev.pampa.fluidweather.core.model.OnsetWord
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.RainLevel
import dev.pampa.fluidweather.core.model.RainLevels
import dev.pampa.fluidweather.core.model.RoutineWindowAssessment
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.model.hourContaining
import dev.pampa.fluidweather.core.model.rainLevel
import dev.pampa.fluidweather.core.weather.NextHoursTimelineModel
import dev.pampa.fluidweather.core.weather.RainOutlook
import dev.pampa.fluidweather.core.weather.RainStretch
import dev.pampa.fluidweather.core.weather.ShortRangeRainStep
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import dev.pampa.fluidweather.nowcast.verdict.AlertThresholds
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.nowcast.verdict.WindowVerdict
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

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
  /** Serie fusa a breve termine (0–6 h: radar + barometro + NWP) per episodi pioggia con isteresi. */
  val shortRangeSteps: List<ShortRangeRainStep> = emptyList(),
  /** Valutazioni delle finestre di routine (`RoutineWindowEvaluator`) per momenti contestuali. */
  val routineAssessments: List<RoutineWindowAssessment> = emptyList(),
  /** Famiglie ([OfficialAlert.lineageKey]) di allerte ufficiali cancellate da un messaggio CAP `Cancel`. */
  val cancelledOfficialLineages: Set<String> = emptySet(),
  /** L'area di cui [officialAlerts] dice tutto ([dev.pampa.fluidweather.core.weather.CapResolution.area]); null se il controllo e' fallito. */
  val officialArea: String? = null,
  /** Quando si e' scaricato quel controllo: due letture della stessa copia non sono due controlli. */
  val officialCheckedAtMillis: Long? = null,
  /** Il radar vedeva gia' piovere qui prima di questo giro: chi e' li' lo sa, e magari ha appena smesso. */
  val rainSeenBefore: Boolean = false,
  /** La localita' salvata su cui e' fatto il giro; null = dove sei. Se c'e', ogni notifica la nomina. */
  val placeName: String? = null,
  /** Il fuso degli orari scritti nelle notifiche: quello del posto. Fascia silenziosa e budget restano in [zone]. */
  val placeZone: ZoneId = zone,
  /** Le ore come le danno i modelli, senza radar e barometro: le stesse che leggeva la 2.1.3. Serve solo a [OnsetWord.HEARD]. */
  val modelHours: List<FusedHour> = fusedHours,
  val placeId: Long = Place.GPS_ID,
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
    val markEpisodeActive: Boolean = false,
    val ordinaryDay: Long? = null,
    val notice: OnsetNotice? = null,
  ) : LedgerMutation {
    override fun apply(ledger: NotificationLedger): NotificationLedger = incrementOrdinary(
      ledger.copy(
        precipitationOnsetMillis = atMillis,
        rainTrayPlaceKey = ledger.rainPlaceKey,
        // La fine detta vale se viene prima di quest'inizio; altrimenti non era la fine, e quella di questa pioggia resta da dire.
        // Anche se nel frattempo e' asciutto: annunciata per l'ora in cui doveva smettere, e' un'altra pioggia.
        precipitationEndMillis = ledger.precipitationEndMillis?.takeUnless { it >= atMillis },
        rainEndSaid = ledger.rainEndSaid && ledger.precipitationEndMillis?.let { it < atMillis } == true,
        nowcastAlertActive = if (clearNowcastActive) false else ledger.nowcastAlertActive,
        rainEpisodeActive = if (markEpisodeActive) true else ledger.rainEpisodeActive,
        rainEpisodeClearSinceMillis = if (markEpisodeActive) null else ledger.rainEpisodeClearSinceMillis,
        rainEpisodeEtaMillis = if (markEpisodeActive) atMillis else ledger.rainEpisodeEtaMillis,
        rainOnset = notice,
      ),
      ordinaryDay,
    )
  }

  /** [over]: ha gia' smesso, e la pioggia si chiude qui; altrimenti resta aperta finche' non e' asciutto davvero. */
  data class PrecipitationEnd(val atMillis: Long, val over: Boolean = false) : LedgerMutation {
    override fun apply(ledger: NotificationLedger): NotificationLedger = ledger.copy(
      precipitationEndMillis = atMillis,
      rainTrayPlaceKey = ledger.rainPlaceKey,
      rainOpenAtMillis = ledger.rainOpenAtMillis.takeUnless { over },
      rainEndSaid = !over,
      rainOnset = ledger.rainOnset?.copy(shown = null),
    )
  }

  data class NowcastAlert(
    val atMillis: Long,
    val probability: Double,
    val ordinaryDay: Long? = null,
    val shownUntilMillis: Long? = null,
    val shownWindow: String? = null,
  ) : LedgerMutation {
    override fun apply(ledger: NotificationLedger): NotificationLedger = incrementOrdinary(
      ledger.copy(
        nowcastAlertAtMillis = atMillis,
        nowcastAlertProbability = probability,
        nowcastAlertActive = true,
        nowcastShownUntilMillis = shownUntilMillis,
        nowcastShownWindow = shownWindow,
      ),
      ordinaryDay,
    )
  }

  data class RoutineNotified(
    val key: String,
    val ordinaryDay: Long? = null,
  ) : LedgerMutation {
    override fun apply(ledger: NotificationLedger): NotificationLedger = incrementOrdinary(
      ledger.copy(
        routineNotifiedKeys = (ledger.routineNotifiedKeys + key)
          .distinct()
          .takeLast(NotificationLedger.MAX_ROUTINE_KEYS),
      ),
      ordinaryDay,
    )
  }

  data class OfficialAlertSent(
    /** Tutte le voci della famiglia: la notifica le dice a turno, quindi sono gia' annunciate. */
    val ids: List<String>,
    val lineageKey: String,
    val mark: OfficialLineageMark,
  ) : LedgerMutation {
    override fun apply(ledger: NotificationLedger): NotificationLedger {
      val updatedIds = (ledger.officialAlertIds - ids.toSet() + ids).takeLast(NotificationLedger.MAX_OFFICIAL_IDS)
      // Si tengono le famiglie che scadono piu' tardi: le altre si dimenticano per prime.
      val updatedLineages = (ledger.officialLineages + (lineageKey to mark))
        .entries
        .sortedByDescending { it.value.untilMillis }
        .take(NotificationLedger.MAX_OFFICIAL_IDS)
        .associate { it.key to it.value }
      return ledger.copy(officialAlertIds = updatedIds, officialLineages = updatedLineages)
    }
  }

  companion object {
    internal fun incrementOrdinary(ledger: NotificationLedger, epochDay: Long?): NotificationLedger {
      if (epochDay == null) return ledger
      val count = if (ledger.ordinarySentEpochDay == epochDay) ledger.ordinarySentCount + 1 else 1
      return ledger.copy(ordinarySentEpochDay = epochDay, ordinarySentCount = count)
    }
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
  /** Cio' che dice la notifica Precipitazioni non vale piu': l'episodio e' rientrato, la fine non si vede piu', ha ripreso. */
  val cancelPrecipitationAlert: Boolean = false,
  /** ID numerici delle notifiche di allerte ufficiali cancellate da CAP `Cancel` da ritirare. */
  val cancelOfficialNotificationIds: List<Int> = emptyList(),
  /** Avvisi gia' dati che valgono ancora ma sono cambiati: chi li ha in tendina li aggiorna in silenzio, scadenza compresa. */
  val refreshed: List<AppNotification> = emptyList(),
  /** Famiglie che non ci sono piu', con la loro notifica: si toglie, e si ricorda se era ancora in tendina. */
  val withdrawn: Map<String, Int> = emptyMap(),
  /** Allerte tolte perche' non c'erano piu', e ricomparse: tornano in tendina senza suonare. */
  val restored: List<PlannedNotification> = emptyList(),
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
 *    giro!) la stessa cosa per lo stesso periodo, con in piu' l'ora esatta che il barometro non sa.
 *    «Troppo frequente» alza le sue soglie di 5 punti per passo ([nowcastPassesFeedback]);
 *  - inizio/fine precipitazione: un evento si annuncia una volta; un altro evento e' tale se
 *    dista piu' di [EVENT_DISTINCT_MILLIS] da quello gia' annunciato. La pioggia resta «aperta»
 *    ([NotificationLedger.rainOpenAtMillis]) finche' non si arriva all'asciutto, anche se sfuma per ore. La fine e' una
 *    previsione: se slitta la notifica si corregge in silenzio, se non se ne vede piu' una si ritira, e non risuona;
 *  - l'inizio lo decidono modelli e radar: il barometro da solo non lo zittisce ([RainOutlook.onset]), e una pioggia forte
 *    entro due ore si dice comunque ([RainOutlook.arriving]). Finche' e' in tendina l'avviso segue lo schermo in silenzio
 *    (livello, ora, tipo);
 *  - una pioggia forte ([RainLevels.STRONG_MM]) suona se nessun avviso l'ha ancora detta forte: a chi ha letto solo di una
 *    debole suona una volta, anche se non ha mai smesso (D-27). Se era gia' forte tace, finche' e' la stessa pioggia;
 *  - episodi di pioggia con isteresi ([RainEpisodeTracker]): ingresso >=70% o >=0,5 mm/h, uscita
 *    sotto il 40% per almeno 20 minuti, e allora la notifica Precipitazioni si ritira da sola;
 *  - momenti delle routine: silenzio nei giorni calmi, un avviso solo per una finestra che inizia
 *    entro [ROUTINE_LEAD_MILLIS] con pioggia probabile ([RoutineWindowAssessment.rainLevel]);
 *  - la fine si dice a chi ha letto l'inizio di quella pioggia ([NotificationLedger.rainOnset]), non a chi l'ha solo presa;
 *  - fascia silenziosa, «Posticipa» e budget giornaliero ([NotificationSettings.dailyOrdinaryBudget],
 *    di serie 2) valgono per gli avvisi ordinari: barometro, inizio pioggia, momenti. Al budget non si ferma una pioggia
 *    forte che nessuno ha annunciato ([Ordinary]). La fine della pioggia non lo consuma. Le allerte ufficiali `Severe`/`Extreme` passano sempre;
 *  - allerte ufficiali: si annuncia una famiglia ([OfficialAlert.lineageKey]) una volta; un `Update`
 *    con un id nuovo tace finche' la gravita' non sale, e allora sostituisce la notifica; se scende la
 *    aggiorna in silenzio, e solo se e' ancora li'. La ritira un `Cancel`, o il secondo controllo di fila della
 *    stessa area che non la trova piu'; se ricompare, torna in silenzio. Al massimo [MAX_OFFICIAL_PER_ROUND] per giro (le altre al giro
 *    dopo: non e' un bollettino, e' una tendina).
 */
object AlertPolicy {

  const val NOWCAST_REPEAT_MILLIS: Long = 3 * 3_600_000L
  const val NOWCAST_ESCALATION: Double = 0.20
  /** Di quanto deve spostarsi la scadenza del barometro perche' valga la pena riscriverlo. */
  const val NOWCAST_REFRESH_MILLIS: Long = 10 * 60_000L
  const val EVENT_DISTINCT_MILLIS: Long = 2 * 3_600_000L
  /** La 2.1.3 leggeva le ore di certi servizi con un'ora di ritardo: la pioggia puo' essere cominciata un'ora prima di quella annunciata. */
  private const val OLD_HOUR_MILLIS = 3_600_000L
  /** Di quanto deve slittare la fine gia' detta perche' valga la pena correggerla. */
  const val END_SHIFT_MILLIS: Long = 15 * 60_000L

  /** L'orizzonte del verdetto: oltre le sei ore le due notifiche non parlano piu' della stessa cosa. */
  const val NOWCAST_HORIZON_MILLIS: Long = 6 * 3_600_000L
  const val MAX_OFFICIAL_PER_ROUND: Int = 3
  /** Quante finestre della stessa allerta entrano a turno in una notifica: una giornata non ne ha di piu'. */
  const val MAX_OFFICIAL_WINDOWS: Int = 4

  /** Gli avvisi che contano nel tetto del giorno. **Chi ci si ferma si decide qui, e solo qui.** */
  private enum class Ordinary(val stopsAtCap: Boolean) {
    BAROMETER(true),
    RAIN(true),
    ROUTINE(true),

    /** [RainStretch.strong], e nessuno l'ha ancora annunciata: suona sempre (D-24), fascia e «Posticipa» a parte. */
    STRONG_RAIN(false),
  }

  /** Quale voce di una famiglia sta in tendina: la piu' grave, poi quella che comincia prima. */
  private val OFFICIAL_ORDER = compareByDescending<OfficialAlert> { it.severityRank() }.thenBy { it.onsetMillis ?: Long.MIN_VALUE }
  const val ROUTINE_LEAD_MILLIS: Long = 2 * 3_600_000L

  const val NOWCAST_ID = 100
  const val PRECIPITATION_ID = 200
  const val OFFICIAL_ID_BASE = 300
  const val SUMMARY_ID = 400
  /** Fuori dall'intervallo delle allerte ufficiali (`OFFICIAL_ID_BASE` + 0..0xFFFF). */
  const val ROUTINE_ID_BASE = 70_000

  /**
   * Un `Cancel` ritira la famiglia con la stessa chiave; se il messaggio non dichiara l'inizio
   * (chiave che finisce con il separatore vuoto) ritira la stessa area e pericolo di qualunque giorno.
   */
  internal fun cancelsLineage(cancelKey: String, familyKey: String): Boolean =
    cancelKey == familyKey ||
      // Solo le chiavi Meteoalarm (fonte|area|pericolo|giorno) hanno il giorno vuoto: una catena NWS con
      // l'id vuoto ("NWS|") non deve ritirare ogni famiglia NWS.
      (cancelKey.endsWith("|") && cancelKey.count { it == '|' } >= 3 && familyKey.startsWith(cancelKey))

  /** L'id in tendina di una famiglia di allerte ([OfficialAlert.lineageKey]). */
  fun officialNotificationId(lineageKey: String): Int = OFFICIAL_ID_BASE + (lineageKey.hashCode() and 0xFFFF)

  /** L'id in tendina di una famiglia: quello ereditato dalla versione precedente, se c'e' ([OfficialLineageMark.notificationId]). */
  internal fun officialNotificationId(lineageKey: String, mark: OfficialLineageMark?): Int =
    mark?.notificationId ?: officialNotificationId(lineageKey)

  /** L'id in tendina che la versione precedente dava a un'allerta: per identificativo, non per famiglia. */
  internal fun legacyOfficialNotificationId(alertId: String): Int = OFFICIAL_ID_BASE + (alertId.hashCode() and 0xFFFF)

  /** Quanto alza le soglie del barometro ogni passo di «Troppo frequente». */
  const val FEEDBACK_STEP_PROBABILITY: Double = 0.05

  /** Il verdetto e' ancora ALLERTA con le soglie alzate dal feedback dell'utente? */
  internal fun nowcastPassesFeedback(verdict: NowcastVerdict, tooFrequentBias: Int): Boolean {
    val raise = tooFrequentBias.coerceIn(0, NotificationSettings.MAX_TOO_FREQUENT_BIAS) * FEEDBACK_STEP_PROBABILITY
    if (raise <= 0.0) return true
    val base = AlertThresholds.DEFAULT
    val raised = base.copy(short01 = base.short01 + raise, medium13 = base.medium13 + raise)
    return raised.levelOf(verdict.windows) == AlertLevel.ALLERTA
  }

  /** Senza scadenza dichiarata, una famiglia si ricorda per [OFFICIAL_MEMORY_FALLBACK_MILLIS]. */
  const val OFFICIAL_MEMORY_FALLBACK_MILLIS: Long = 48 * 3_600_000L

  internal fun officialMemoryUntil(alert: OfficialAlert, nowMillis: Long): Long =
    alert.expiresMillis?.takeIf { it > nowMillis } ?: (nowMillis + OFFICIAL_MEMORY_FALLBACK_MILLIS)

  /** Quando smette di essere vero «pioggia probabile entro un'ora», «fra una e tre ore»... */
  internal fun nowcastWindowEnd(window: String, nowMillis: Long): Long = nowMillis + when (window) {
    "0-1h" -> 3_600_000L
    "1-3h" -> 3 * 3_600_000L
    else -> NOWCAST_HORIZON_MILLIS
  }

  /** L'impronta di cio' che si legge in tendina, uguale fra un processo e l'altro (gli enum non lo sono). */
  private fun AppNotification.fingerprint(): Int =
    generateSequence(this) { it.next }.joinToString("\n") { "${it.openDeepLink}|${it.title}|${it.bigText}|${it.expiresAtMillis}|${it.nextAtMillis}" }.hashCode()

  /** L'impronta di un avviso di pioggia: se non cambia non si riscrive. */
  private fun AppNotification.print(): Int = listOf(title, text, expiresAtMillis).hashCode()

  fun routineNotificationId(routineId: String): Int = ROUTINE_ID_BASE + (routineId.hashCode() and 0x0FFF)

  private const val MAX_REMOTE_LINE = 160
  private const val MAX_REMOTE_PARAGRAPH = 1_500
  // I caratteri di formato (bidi, zero-width) spariscono: uno spazio al loro posto spezzerebbe le
  // parole («Tos\u200Bcana»). I controlli invece valgono come separatori.
  private val REMOTE_FORMAT = Regex("\\p{Cf}+")
  private val REMOTE_CONTROL_LINE = Regex("\\p{Cc}+")
  private val REMOTE_CONTROL_PARAGRAPH = Regex("[\\x00-\\x09\\x0B-\\x1F\\x7F-\\x9F]+")
  private val REMOTE_SPACE_RUN = Regex(" {2,}")

  /** Una riga di testo remoto: niente controlli/formato, spazi compattati, al piu' [max] code point. */
  internal fun remoteLine(raw: String?, max: Int): String? =
    raw?.replace(REMOTE_FORMAT, "")?.replace(REMOTE_CONTROL_LINE, " ")?.replace(ROUTINE_NAME_SPACES, " ")?.trim()?.takeIf { it.isNotEmpty() }?.let { cutCodePoints(it, max) }

  /** Un paragrafo di testo remoto: tiene gli a capo, toglie il resto dei controlli e i caratteri bidi. */
  internal fun remoteParagraph(raw: String?): String? =
    raw?.replace("\r\n", "\n")?.replace(REMOTE_FORMAT, "")?.replace(REMOTE_CONTROL_PARAGRAPH, " ")
      ?.replace(REMOTE_SPACE_RUN, " ")?.trim()?.takeIf { it.isNotEmpty() }
      ?.let { cutCodePoints(it, MAX_REMOTE_PARAGRAPH) }

  private fun cutCodePoints(text: String, max: Int): String {
    if (text.codePointCount(0, text.length) <= max) return text
    return text.substring(0, text.offsetByCodePoints(0, max - 1)).trimEnd() + "…"
  }

  private const val MAX_ROUTINE_NAME_CODE_POINTS = 40
  private val ROUTINE_NAME_UNSAFE = Regex("[\\p{Cc}\\p{Cf}]")
  private val ROUTINE_NAME_SPACES = Regex("\\s+")

  /** Nome della routine pronto per la tendina: senza caratteri di controllo/formato, al piu' 40 code point. */
  internal fun safeRoutineName(raw: String): String? {
    val clean = raw.replace(ROUTINE_NAME_UNSAFE, "").replace(ROUTINE_NAME_SPACES, " ").trim()
    if (clean.isEmpty()) return null
    val count = clean.codePointCount(0, clean.length)
    if (count <= MAX_ROUTINE_NAME_CODE_POINTS) return clean
    return clean.substring(0, clean.offsetByCodePoints(0, MAX_ROUTINE_NAME_CODE_POINTS - 1)).trimEnd() + "…"
  }

  /** Il canale delle precipitazioni ha gia' consegnato l'inizio di questa pioggia entro l'orizzonte? */
  private fun alreadyAnnouncedPreviously(inputs: AlertInputs): Boolean {
    if (!inputs.settings.precipitation) return false
    val horizonEnd = inputs.nowMillis + NOWCAST_HORIZON_MILLIS
    val knownOnset = inputs.ledger.precipitationOnsetMillis
    return knownOnset != null && knownOnset in inputs.nowMillis..horizonEnd
  }

  /** Una pioggia annunciata finisce una volta (D-29): se riprende in silenzio, in silenzio smette. Quella annunciata dopo ha la sua. */
  private fun endUnsaid(ledger: NotificationLedger): Boolean =
    ledger.precipitationEndMillis?.let { said -> ledger.precipitationOnsetMillis?.let { it > said } == true } != false

  /**
   * La pioggia annunciata dalla 2.1.3 ([OnsetWord.HEARD]), vista col cielo di adesso. E' in corso solo se piove: se no si direbbe finita
   * una pioggia mai arrivata, o smessa da ore. E si crede forte solo se e' forte l'ora annunciata, o quella prima (la 2.1.3 leggeva certe
   * ore in ritardo, mai in anticipo): una forte che comincia dopo e' una notizia (D-27). L'ora si guarda nei modelli, dove resta anche
   * passata: l'inizio del tratto lo spostano il radar e l'orologio, e una forte gia' annunciata risuonerebbe.
   */
  private fun heardFromOldApp(inputs: AlertInputs): NotificationLedger {
    val ledger = inputs.ledger
    val heard = ledger.rainOnset ?: return ledger
    val now = inputs.nowMillis
    val outlook = RainOutlook.of(NextHoursTimelineModel.of(inputs.shortRangeSteps), inputs.fusedHours, now)
    if (outlook.now == RainLevel.UNKNOWN && !inputs.rainingNow) return ledger
    val falling = inputs.rainingNow || outlook.now == RainLevel.LIKELY
    val strong = inputs.modelHours.any {
      it.timestampMillis - heard.atMillis in -OLD_HOUR_MILLIS..0 && it.rainLevel == RainLevel.LIKELY &&
        (it.values[FusionVariables.PRECIPITATION]?.value ?: 0.0) >= RainLevels.STRONG_MM
    }
    return ledger.copy(
      rainOpenAtMillis = ledger.rainSeenAtMillis?.takeIf { falling && now - it <= NotificationLedger.RAIN_OPEN_MILLIS },
      rainOnset = heard.copy(word = if (strong) OnsetWord.STRONG else OnsetWord.LIKELY),
    )
  }

  fun decide(inputs: AlertInputs, texts: NotificationTexts): AlertDecision =
    decideNow(if (inputs.ledger.rainOnset?.word == OnsetWord.HEARD) inputs.copy(ledger = heardFromOldApp(inputs)) else inputs, texts)

  internal fun ownsRainAlert(ledger: NotificationLedger): Boolean {
    val owner = ledger.rainTrayPlaceKey ?: return true
    return BackgroundCycle.sameRainPlace(owner, ledger.rainPlaceKey ?: return false)
  }

  private fun decideNow(inputs: AlertInputs, texts: NotificationTexts): AlertDecision {
    val planned = mutableListOf<PlannedNotification>()
    var baseLedger = inputs.ledger
    var cancelNowcast = false
    var cancelPrecipitation = false
    val cancelOfficialIds = mutableListOf<Int>()
    val refreshed = mutableListOf<AppNotification>()
    val withdrawn = linkedMapOf<String, Int>()
    val restored = mutableListOf<PlannedNotification>()

    val zonedNow = Instant.ofEpochMilli(inputs.nowMillis).atZone(inputs.zone)
    val todayEpochDay = zonedNow.toLocalDate().toEpochDay()
    val inQuietHours = inputs.settings.isQuietHour(zonedNow.hour)
    val inSnooze = inputs.ledger.snoozedUntilMillis?.let { inputs.nowMillis < it } == true
    val budgetLimit = inputs.settings.dailyOrdinaryBudget
    var ordinaryUsedToday = if (inputs.ledger.ordinarySentEpochDay == todayEpochDay) {
      inputs.ledger.ordinarySentCount
    } else {
      0
    }
    val ordinaryBlockedByQuietOrSnooze = inQuietHours || inSnooze

    fun canEmit(what: Ordinary): Boolean =
      !ordinaryBlockedByQuietOrSnooze && !(what.stopsAtCap && budgetLimit > 0 && ordinaryUsedToday >= budgetLimit)

    fun reserveOrdinarySlot(): Long? {
      if (budgetLimit <= 0) return null
      ordinaryUsedToday++
      return todayEpochDay
    }

    // Chiesto prima della pioggia: dove l'avviso d'inizio non arriva (canale spento in Android) il barometro ne prende il posto,
    // non se ne aggiunge uno, e quello di una pioggia forte oltre il tetto non lo fa passare.
    val barometerFits = canEmit(Ordinary.BAROMETER)

    val rainActions = listOf(
      NotificationActionSpec(NotificationActionKeys.FOLLOW_RAIN, texts.actionFollowRain(), opensApp = false),
      NotificationActionSpec(NotificationActionKeys.FEEDBACK_USEFUL, texts.actionUseful(), opensApp = false),
      NotificationActionSpec(NotificationActionKeys.FEEDBACK_TOO_FREQUENT, texts.actionTooFrequent(), opensApp = false),
    )
    val feedbackActions = listOf(
      NotificationActionSpec(NotificationActionKeys.OPEN_RADAR, texts.actionOpenRadar(), opensApp = true),
      NotificationActionSpec(NotificationActionKeys.FEEDBACK_USEFUL, texts.actionUseful(), opensApp = false),
      NotificationActionSpec(NotificationActionKeys.FEEDBACK_TOO_FREQUENT, texts.actionTooFrequent(), opensApp = false),
    )

    val place = inputs.placeName?.let(::safeRoutineName)
    fun titled(title: String): String = if (place != null) "$title · $place" else title

    // ------------------------------------------------------ 1) inizio/fine precipitazione + episodi
    var scheduledOnsetIndex: Int? = null
    var scheduledOnsetAtMillis: Long? = null
    if (inputs.settings.precipitation) {
      val now = inputs.nowMillis
      val outlook = RainOutlook.of(NextHoursTimelineModel.of(inputs.shortRangeSteps), inputs.fusedHours, now)
      val dryNow = outlook.now == RainLevel.DRY && !inputs.rainingNow
      val open = inputs.ledger.rainOpenAtMillis
      val transition = PrecipitationTransitions.next(outlook, open != null, inputs.ledger.rainSeenAtMillis)
        // Se si vede piovere, un'ora che i modelli danno asciutta non e' la fine.
        ?.takeUnless { it.kind == TransitionKind.END && it.atMillis <= now && inputs.rainingNow }
      val episodeEval = if (inputs.shortRangeSteps.isNotEmpty() || inputs.ledger.rainEpisodeActive) {
        RainEpisodeTracker.evaluate(
          nowMillis = inputs.nowMillis,
          ledger = inputs.ledger,
          shortRangeSteps = inputs.shortRangeSteps,
          fusedHours = inputs.fusedHours,
          rainingNow = inputs.rainingNow,
          tooFrequentBias = inputs.settings.tooFrequentBias,
        )
      } else {
        null
      }
      // Che pioggia e': quando ha smesso, quella in vista e' gia' la prossima.
      val rainKind = if (outlook.now == RainLevel.LIKELY) outlook.stretches.first().kind else inputs.ledger.rainKind
      fun endNotification(atMillis: Long) = AppNotification(
        channel = NotificationChannelKind.PRECIPITATION,
        id = PRECIPITATION_ID,
        openDeepLink = WeatherNotifyChannels.deepLinkFor(NotificationChannelKind.PRECIPITATION, inputs.placeId),
        title = titled(texts.endTitle((if (atMillis > now) PrecipitationTransitions.endingKind(outlook, atMillis) else null) ?: rainKind)),
        text = if (atMillis <= now) texts.endedText() else texts.endText(texts.time(atMillis, inputs.placeZone)),
        urgency = NotificationUrgency.CLEAR,
        actions = feedbackActions,
        expiresAtMillis = atMillis + 3_600_000L,
      )

      /**
       * Lo stesso livello e la stessa ora che si leggono sullo schermo; [at] e' quando comincia, o quando e' cominciata. [heavier]:
       * si era gia' detta in arrivo, ma debole: il titolo dice perche' risuona.
       */
      fun onsetNotification(onset: RainStretch, at: Long, heavier: Boolean): AppNotification {
        val likely = onset.level == RainLevel.LIKELY
        val here = inputs.placeName == null
        val time = texts.time(at, inputs.placeZone)
        // Probabile per i millimetri: «in arrivo (13%)» non si scrive, basta l'ora.
        val percent = onset.percent?.takeIf { it >= RainLevels.LIKELY_PERCENT }?.roundToInt()
        val soon = at > now && at - now <= PrecipitationTransitions.LEAD_MILLIS
        val end = outlook.stretches.firstOrNull { it.level == RainLevel.DRY && it.startMillis > maxOf(at, now) }?.startMillis
          ?.takeIf { !soon && it <= now + RainEpisodeTracker.EPISODE_HORIZON_MILLIS }
        return AppNotification(
          channel = NotificationChannelKind.PRECIPITATION,
          id = PRECIPITATION_ID,
          openDeepLink = WeatherNotifyChannels.deepLinkFor(NotificationChannelKind.PRECIPITATION, inputs.placeId),
          title = titled(if (!likely) texts.onsetPossibleTitle(onset.kind) else if (heavier) texts.onsetHeavierTitle(onset.kind) else texts.onsetTitle(onset.kind)),
          text = when {
            !likely -> texts.onsetPossibleText(time.takeIf { at > now }, here)
            at <= now -> texts.episodeNowText(percent)
            soon || percent == null -> texts.onsetText(time, here)
            end != null -> texts.episodeEtaEndText(time, texts.time(end, inputs.placeZone), percent)
            else -> texts.episodeEtaText(time, percent)
          },
          urgency = NotificationUrgency.WATCH,
          actions = rainActions,
          // Le ore fuse valgono un'ora: passata quella, «inizia verso le 16» non dice piu' niente.
          expiresAtMillis = end ?: (at + 3_600_000L),
        )
      }

      // [rungAt] e' l'ora che ha suonato; quella in tendina intanto puo' essere passata in silenzio a un'altra.
      val rungAt = inputs.ledger.precipitationOnsetMillis
      val wetNow = inputs.rainingNow || outlook.now == RainLevel.LIKELY
      // L'inizio letto di questa pioggia; null se nessuno l'ha annunciata. Passate due ore senza, quella che si vede e' un'altra: se
      // la tendina e' gia' passata a lei nessuno l'ha sentita, come se fosse suonata solo «possibile».
      val notice = inputs.ledger.rainOnset?.let {
        val shifted = it.atMillis.takeIf { at -> rungAt == null || abs(at - rungAt) <= EVENT_DISTINCT_MILLIS }
        val last = maxOf(rungAt ?: 0L, shifted ?: 0L, inputs.ledger.precipitationEndMillis ?: 0L, open ?: 0L)
        when {
          // Quella della 2.1.3 si decide al primo giro coi dati, anche se arrivano tardi.
          it.word == OnsetWord.HEARD -> it
          now - last <= EVENT_DISTINCT_MILLIS || !wetNow && open != null -> it
          it.shown != null -> it.copy(word = OnsetWord.POSSIBLE)
          else -> null
        }
      }
      val strong = outlook.stretches.firstOrNull { it.strong && it.startMillis <= now + RainEpisodeTracker.EPISODE_HORIZON_MILLIS }
      // Di una pioggia debole gia' cominciata non c'e' piu' da avvisare: si parla di quella forte che la segue.
      val arriving = outlook.arriving?.let { if (it.startMillis <= now) strong ?: it else it }
      val arrivingAt = maxOf(arriving?.startMillis ?: now, now)
      val heavy = strong != null && arriving == strong
      fun near(atMillis: Long?) = atMillis != null && abs(arrivingAt - atMillis) <= EVENT_DISTINCT_MILLIS
      // E' quella che ha suonato, o la sua continuazione: anche la pioggia che riprende dopo una pausa non e' un altro arrivo.
      val same = near(rungAt) || near(open)
      // Di una forte che deve arrivare conta solo se un avviso l'ha gia' detta forte (D-27), e se dopo non si e' letto che smetteva.
      val heardWeak = notice != null && notice.word < OnsetWord.STRONG && arrivingAt > now
      val endRead = inputs.ledger.precipitationEndMillis?.let { it > (rungAt ?: 0L) && it <= arrivingAt } == true
      val told = !endRead && (near(rungAt) || notice != null && (wetNow || near(open)))
      // Per modelli e radar e' la pioggia gia' annunciata, che il barometro sullo schermo ha solo abbassato: non e' un altro arrivo.
      val lowered = notice != null && inputs.ledger.rainEpisodeActive && arriving != outlook.onset
      // La fine della pioggia e' una buona notizia: non consuma il budget, ma rispetta fascia e posticipo, e viene prima dell'arrivo
      // della prossima. E' quella della pioggia annunciata: se deve ancora venire, «dovrebbe aver gia' smesso» parlerebbe di lei.
      val endToSay = transition?.takeIf {
        it.kind == TransitionKind.END && notice != null && (rungAt ?: 0L) < it.atMillis && !ordinaryBlockedByQuietOrSnooze &&
          !inputs.ledger.rainEndSaid && endUnsaid(inputs.ledger)
      }
      // Il momento e' quello di tutta l'app, non il primo passo sopra la soglia dell'episodio.
      val due = transition?.kind == TransitionKind.ONSET || transition == null && episodeEval?.shouldNotifyEpisodeOnset == true || heavy && arrivingAt > now
      val onsetToSay = arriving?.takeIf {
        due && endToSay == null && canEmit(if (heavy) Ordinary.STRONG_RAIN else Ordinary.RAIN) && !(inputs.rainSeenBefore && arrivingAt <= now) &&
          if (heavy) !told || heardWeak else !same && !lowered
      }

      // In tendina c'e' una notifica sola: l'inizio se [OnsetNotice.shown] c'e', altrimenti la fine. Cio' che dice si segue in silenzio.
      if (onsetToSay == null && endToSay == null && notice?.shown == null) {
        val saidEnd = inputs.ledger.precipitationEndMillis
        if (saidEnd != null && inputs.ledger.rainEndSaid && outlook.now != RainLevel.UNKNOWN) {
          val end = if (dryNow) now else outlook.nextDry?.startMillis?.takeUnless { outlook.now == RainLevel.DRY }
          if (end == null) {
            cancelPrecipitation = true
            baseLedger = baseLedger.copy(precipitationEndMillis = null)
          } else if (dryNow || abs(end - saidEnd) >= END_SHIFT_MILLIS) {
            refreshed += endNotification(end).copy(onlyAlertOnce = true)
            baseLedger = baseLedger.copy(precipitationEndMillis = if (dryNow) minOf(now, saidEnd) else end)
          }
        } else if (saidEnd != null && now - saidEnd in 0 until 3_600_000L && outlook.now == RainLevel.LIKELY) {
          // «Dovrebbe aver gia' smesso», e invece ha ripreso.
          cancelPrecipitation = true
        }
      }
      // «Posticipa» rimanda la fine, non la cancella.
      val closed = dryNow && !(inSnooze && !inQuietHours && !inputs.ledger.rainEndSaid)
      baseLedger = baseLedger.copy(
        rainOpenAtMillis = when {
          wetNow -> now
          closed -> null
          else -> open
        },
        rainOnset = notice,
        rainEndSaid = inputs.ledger.rainEndSaid && !dryNow,
        rainKind = rainKind,
        rainSeenAtMillis = if (outlook.now == RainLevel.UNKNOWN) inputs.ledger.rainSeenAtMillis else now,
      )

      if (episodeEval != null) {
        if (episodeEval.shouldAutoDismiss) {
          // La fine, da dire o gia' detta, ha preso il posto della notifica dell'inizio: ritirarla farebbe sparire lei.
          val endShown = inputs.ledger.precipitationEndMillis?.let { it >= (inputs.ledger.precipitationOnsetMillis ?: it) } == true
          if (endToSay == null && !endShown) cancelPrecipitation = true
          baseLedger = baseLedger.copy(
            rainEpisodeActive = false,
            rainEpisodeClearSinceMillis = null,
            rainEpisodeEtaMillis = null,
          )
        } else if (inputs.ledger.rainEpisodeActive) {
          baseLedger = baseLedger.copy(
            rainEpisodeActive = episodeEval.nextActive,
            rainEpisodeClearSinceMillis = episodeEval.nextClearSinceMillis,
            rainEpisodeEtaMillis = episodeEval.etaStartMillis,
          )
        }
      }

      if (cancelPrecipitation) {
        // Pianificarne un'altra sullo stesso id la farebbe suonare e sparire subito, bruciando anche il budget.
        baseLedger = baseLedger.copy(rainOnset = baseLedger.rainOnset?.copy(shown = null))
      } else if (onsetToSay != null) {
        val slotDay = reserveOrdinarySlot()
        // Dopo «Pioggia in arrivo» un altro «Pioggia in arrivo» non direbbe che cosa c'e' di nuovo; dopo «possibile» si'.
        val heavier = heavy && told && notice?.word == OnsetWord.LIKELY
        val notification = onsetNotification(onsetToSay, arrivingAt, heavier)
        scheduledOnsetIndex = planned.size
        scheduledOnsetAtMillis = arrivingAt
        planned += PlannedNotification(
          notification = notification,
          mutation = LedgerMutation.PrecipitationOnset(
            atMillis = arrivingAt,
            markEpisodeActive = transition == null || inputs.shortRangeSteps.isNotEmpty(),
            ordinaryDay = slotDay,
            notice = OnsetNotice(
              word = if (onsetToSay.level != RainLevel.LIKELY) OnsetWord.POSSIBLE else if (heavier) OnsetWord.HEAVIER else if (onsetToSay.strong) OnsetWord.STRONG else OnsetWord.LIKELY,
              atMillis = arrivingAt,
              shown = notification.print(),
            ),
          ),
        )
      } else if (endToSay != null) {
        planned += PlannedNotification(
          notification = endNotification(endToSay.atMillis),
          mutation = LedgerMutation.PrecipitationEnd(endToSay.atMillis, over = endToSay.atMillis <= now),
        )
      } else if (notice != null && outlook.now != RainLevel.UNKNOWN) {
        val next = arriving ?: outlook.stretches.firstOrNull { it.level == RainLevel.POSSIBLE }
        if (notice.shown != null && next != null) {
          val at = if (next.startMillis > now) next.startMillis else minOf(notice.atMillis, now)
          val update = onsetNotification(next, at, heavier = told && notice.word == OnsetWord.HEAVIER)
          val expired = update.expiresAtMillis?.let { it <= now } == true
          // Scaduto non si riscrive piu', e cio' che diceva prima puo' non essere piu' vero: si toglie.
          if (expired) cancelPrecipitation = true
          else if (update.print() != notice.shown) refreshed += update.copy(onlyAlertOnce = true)
          baseLedger = baseLedger.copy(rainOnset = OnsetNotice(notice.word, at, update.print().takeUnless { expired }))
        }
      }
    } else {
      // Precipitazioni spento a episodio aperto: l'episodio si chiude qui. Restando aperto, alla
      // riaccensione il primo episodio nuovo non si annuncerebbe finche' non passano 20 minuti asciutti.
      baseLedger = baseLedger.copy(rainOpenAtMillis = null, rainEndSaid = false, rainOnset = null, rainEpisodeActive = false, rainEpisodeClearSinceMillis = null, rainEpisodeEtaMillis = null)
    }

    // L'episodio evolve anche se la tendina nel frattempo parla di un altro posto.
    if (!ownsRainAlert(inputs.ledger)) {
      cancelPrecipitation = false
      refreshed.removeAll { it.id == PRECIPITATION_ID }
    } else if (cancelPrecipitation) {
      baseLedger = baseLedger.copy(rainTrayPlaceKey = NotificationLedger.NO_PLACE)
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
        // Il feedback «Troppo frequente» alza le soglie vere dell'ALLERTA (0,55 a breve, 0,60 a medio)
        // di 5 punti per passo: il verdetto deve restare ALLERTA anche con le soglie alzate.
        val allowedNowcast = strongest != null &&
          nowcastPassesFeedback(verdict, inputs.settings.tooFrequentBias) &&
          barometerFits
        fun nowcastNotification(strongest: WindowVerdict, quiet: Boolean): AppNotification {
          val factors = strongest.topFactors.take(2).joinToString(", ") { factor ->
            texts.factorLabel(factor.name) + if (factor.contribution > 0) " ▲" else " ▼"
          }
          return AppNotification(
            channel = NotificationChannelKind.NOWCAST_ALERT,
            id = NOWCAST_ID,
            openDeepLink = WeatherNotifyChannels.deepLinkFor(NotificationChannelKind.NOWCAST_ALERT, inputs.placeId),
            title = texts.nowcastTitle(),
            text = texts.nowcastText(strongest.window, (strongest.probability * 100).toInt()),
            bigText = texts.nowcastBigText(
              window = strongest.window,
              probabilityPercent = (strongest.probability * 100).toInt(),
              lowPercent = (strongest.probabilityLow * 100).toInt(),
              highPercent = (strongest.probabilityHigh * 100).toInt(),
              factors = factors.takeIf { it.isNotBlank() },
            ),
            urgency = if (quiet) NotificationUrgency.INFO else NotificationUrgency.ALARM,
            actions = feedbackActions,
            onlyAlertOnce = quiet,
            expiresAtMillis = nowcastWindowEnd(strongest.window, inputs.nowMillis),
          )
        }
        val nowcastPlan = if (allowedNowcast && strongest != null) {
          val lastAt = inputs.ledger.nowcastAlertAtMillis
          val lastProbability = inputs.ledger.nowcastAlertProbability ?: 0.0
          val due = lastAt == null ||
            inputs.nowMillis - lastAt !in 0 until NOWCAST_REPEAT_MILLIS ||
            strongest.probability >= lastProbability + NOWCAST_ESCALATION
          if (due) {
            val slotDay = if (sameRoundOnsetCoversHorizon) {
              if (budgetLimit > 0) todayEpochDay else null
            } else {
              reserveOrdinarySlot()
            }
            val notification = nowcastNotification(strongest, quiet = false)
            PlannedNotification(
              notification = notification,
              mutation = LedgerMutation.NowcastAlert(
                atMillis = inputs.nowMillis,
                probability = strongest.probability,
                shownUntilMillis = notification.expiresAtMillis,
                shownWindow = strongest.window,
                ordinaryDay = slotDay,
              ),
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
            mutation = (onsetItem.mutation as LedgerMutation.PrecipitationOnset).copy(clearNowcastActive = clearActive),
            cancelNowcastOnDeliver = clearActive,
            fallbackOnUndelivered = nowcastPlan,
          )
        } else if (nowcastPlan != null) {
          planned += nowcastPlan
        } else if (strongest != null && inputs.ledger.nowcastAlertActive) {
          // Il barometro e' ancora in allerta: l'avviso «entro un'ora» non deve sparire dopo un'ora. Non suona e non conta
          // nel tetto del giorno; il passo tiene quieta la tendina in sorveglianza, dove si passa di qui ogni minuto.
          val until = nowcastWindowEnd(strongest.window, inputs.nowMillis)
          val previous = inputs.ledger.nowcastShownUntilMillis
          if (strongest.window != inputs.ledger.nowcastShownWindow || previous == null || abs(until - previous) >= NOWCAST_REFRESH_MILLIS) {
            refreshed += nowcastNotification(strongest, quiet = true)
            baseLedger = baseLedger.copy(nowcastShownUntilMillis = until, nowcastShownWindow = strongest.window)
          }
        }
      } else if (inputs.ledger.nowcastAlertActive) {
        cancelNowcast = true
        baseLedger = baseLedger.copy(nowcastAlertActive = false)
      }
    }

    // --------------------------------------------------- 3) momenti contestuali (silenziosi nei giorni calmi)
    if (inputs.settings.precipitation && inputs.settings.routineMoments && inputs.routineAssessments.isNotEmpty()) {
      for (assessment in inputs.routineAssessments) {
        if (!canEmit(Ordinary.ROUTINE)) break
        val occurrence = assessment.occurrence
        val start = occurrence.interval.startMillis
        // Avvisa solo per finestre imminenti entro 2 ore, mai su giorni calmi/asciutti.
        if (start !in inputs.nowMillis..(inputs.nowMillis + ROUTINE_LEAD_MILLIS)) continue
        // «Pioggia prevista» si dice dove lo dice il resto dell'app, non per una traccia ne' per una pioggia possibile.
        if (assessment.rainLevel != RainLevel.LIKELY) continue
        val key = "${occurrence.routine.id}@$start"
        if (key in inputs.ledger.routineNotifiedKeys) continue
        val windowLabel = "${texts.time(start, inputs.placeZone)}–${texts.time(occurrence.interval.endMillis, inputs.placeZone)}"
        // Il nome della routine lo scrive l'utente (e arriva anche dal sync): niente controlli/bidi, lunghezza limitata.
        val routineName = safeRoutineName(occurrence.routine.name) ?: continue
        val slotDay = reserveOrdinarySlot()
        val notification = AppNotification(
          channel = NotificationChannelKind.PRECIPITATION,
          id = routineNotificationId(occurrence.routine.id),
          title = titled(texts.routineTitle(routineName)),
          text = texts.routineRainText(routineName, windowLabel),
          urgency = NotificationUrgency.WATCH,
          openDeepLink = WeatherNotifyChannels.placeLink("hourly", inputs.placeId),
          actions = feedbackActions,
          // Il nome della routine e' dell'utente («Palestra», «Scuola di Anna»): non a schermo bloccato.
          sensitive = true,
          expiresAtMillis = occurrence.interval.endMillis,
        )
        planned += PlannedNotification(
          notification = notification,
          mutation = LedgerMutation.RoutineNotified(key = key, ordinaryDay = slotDay),
        )
      }
    }

    // --------------------------------------------------------- 4) allerte ufficiali CAP (famiglie, Cancel, escalation)
    // Si annuncia una FAMIGLIA ([OfficialAlert.lineageKey]: fonte, area, pericolo), non un identificativo:
    // Meteoalarm riemette lo stesso avviso come `Update` con un id nuovo, e suonare a ogni riemissione e'
    // rumore. Suona di nuovo solo un'escalation (giallo -> arancione -> rosso); un `Cancel` ritira la
    // notifica della famiglia. Le allerte `Severe`/`Extreme` bucano fascia silenziosa e posticipo; le
    // minori aspettano la fine della fascia (non si perdono: restano fuori dal registro). Aspetta solo
    // cio' che suona: la tendina si corregge subito.
    // Una famiglia ha una notifica sola: quando una voce finisce ci entra la successiva ([AppNotification.next]),
    // cosi' la tendina non resta mai vuota con un'allerta in vigore.
    if (inputs.settings.officialAlerts) {
      val nowMillis = inputs.nowMillis
      var lineages = baseLedger.officialLineages.filterValues { it.untilMillis > nowMillis }
      val live = inputs.officialAlerts.filter { it.isActive(nowMillis) && !it.msgType.equals("Cancel", ignoreCase = true) }
      // Un `Cancel` senza inizio ritira area e pericolo di ogni giorno: non pero' una famiglia che ha ancora
      // un'allerta in feed (quella del giorno dopo), che altrimenti sparirebbe dalla tendina mentre vale.
      val liveKeys = live.flatMapTo(mutableSetOf()) { it.lineageKeyCandidates() }
      // Meteoalarm non mette i `Cancel` nei feed: un'allerta annullata sparisce e basta. Vale solo per l'area
      // controllata: di quella di un altro posto questo feed non dice niente.
      val area = inputs.officialArea?.let { remoteLine(it, MAX_REMOTE_LINE) }
      val cancelledLineages = lineages.keys.filter { key ->
        key !in liveKeys && inputs.cancelledOfficialLineages.any { cancelsLineage(it, key) }
      }
      // L'id ereditato e quello della chiave: il secondo, se mai usato, non resta orfano.
      cancelledLineages.forEach { key ->
        cancelOfficialIds += officialNotificationId(key, lineages[key])
        cancelOfficialIds += officialNotificationId(key)
      }
      lineages = lineages - cancelledLineages.toSet()
      val checkedAt = inputs.officialCheckedAtMillis ?: nowMillis
      val missing = lineages.filter { (key, mark) -> key !in liveKeys && area != null && mark.area == area && mark.withdrawn == null }
      val gone = missing.filterValues { mark -> mark.missedAtMillis?.let { checkedAt > it } == true }
      gone.forEach { (key, mark) -> withdrawn[key] = officialNotificationId(key, mark) }
      lineages = lineages + missing.mapValues { (key, mark) ->
        if (key in gone) mark.copy(withdrawn = false) else mark.copy(missedAtMillis = mark.missedAtMillis ?: checkedAt)
      }
      var knownIds = baseLedger.officialAlertIds

      // La famiglia gia' nota dell'allerta sotto una qualsiasi delle sue chiavi (catene NWS), o la sua chiave.
      fun familyOf(alert: OfficialAlert): String =
        alert.lineageKeyCandidates().firstOrNull { it in lineages } ?: alert.lineageKey()

      val families = live.groupBy(::familyOf).mapValues { (_, voices) -> voices.sortedWith(OFFICIAL_ORDER) }
      for ((key, voices) in families) {
        val until = voices.maxOf { officialMemoryUntil(it, nowMillis) }
        val mark = lineages[key]
        // Annunciata da una versione precedente (id noto, nessuna famiglia): la famiglia si registra in
        // silenzio e resta su quella notifica, cosi' una riemissione tace e un `Cancel` o un'escalation
        // agiscono su cio' che l'utente ha gia' in tendina invece di affiancargli un doppione.
        val legacy = voices.firstOrNull { it.id in knownIds }
        lineages = when {
          // La memoria dura quanto l'ultima voce in feed: finita la prima finestra, la seconda e' gia' annunciata.
          mark != null -> lineages + (key to mark.copy(untilMillis = until))
          legacy != null -> lineages + (key to OfficialLineageMark(legacy.severityRank(), until, legacyOfficialNotificationId(legacy.id)))
          else -> lineages
        }
      }

      fun notificationOf(voices: List<OfficialAlert>, key: String, quiet: Boolean, windows: Int = 1): AppNotification {
        val alert = voices.first()
        // Le voci che valgono ancora quando questa finisce: la notifica passa a loro da sola.
        val after = alert.expiresMillis?.let { end -> voices.filter { it.expiresMillis == null || it.expiresMillis!! > end } }.orEmpty()
        val next = if (after.isEmpty() || windows == MAX_OFFICIAL_WINDOWS) null else notificationOf(after, key, quiet = true, windows + 1)
        // Testo remoto: il contenuto resta quello della fonte, ma senza controlli e caratteri bidi
        // (che rigirerebbero la riga in tendina) e con un tetto di lunghezza.
        val headline = remoteLine(alert.headline, MAX_REMOTE_LINE)
        val whereAndWhen = listOfNotNull(
          remoteLine(alert.areaDescription, MAX_REMOTE_LINE),
          alert.onsetMillis?.takeIf { it > nowMillis }?.let { texts.officialFrom(it, inputs.placeZone) },
          alert.expiresMillis?.let { texts.officialUntil(it, inputs.placeZone) },
        ).joinToString(" · ").takeIf { it.isNotEmpty() }
        return AppNotification(
          channel = NotificationChannelKind.OFFICIAL_ALERTS,
          // Per famiglia: l'escalation sostituisce in tendina l'avviso meno grave, non gli si affianca.
          id = officialNotificationId(key, lineages[key]),
          openDeepLink = WeatherNotifyChannels.deepLinkFor(NotificationChannelKind.OFFICIAL_ALERTS, inputs.placeId),
          title = titled(remoteLine(texts.officialTitle(alert), MAX_REMOTE_LINE) ?: alert.source.label),
          text = whereAndWhen ?: headline ?: alert.source.label,
          bigText = buildString {
            whereAndWhen?.let { append(it).append("\n\n") }
            headline?.let { append(it).append("\n\n") }
            remoteParagraph(alert.description)?.let { append(it).append("\n\n") }
            remoteParagraph(alert.instruction)?.let { append(it).append("\n\n") }
            alert.sentMillis?.let { append(texts.officialSent(it, inputs.placeZone)).append(" · ") }
            append(texts.officialSource()).append(alert.source.label)
            remoteLine(alert.sender, MAX_REMOTE_LINE)?.let { append(" · ").append(it) }
            append(texts.officialVerbatim())
          },
          urgency = if (quiet) NotificationUrgency.INFO else NotificationUrgency.ALARM,
          onlyAlertOnce = quiet,
          expiresAtMillis = if (next == null) alert.expiresMillis else next.expiresAtMillis,
          next = next,
          nextAtMillis = if (next == null) null else alert.expiresMillis,
        )
      }

      var announced = 0
      // Dalla piu' grave, e a parita' nell'ordine del feed.
      for ((key, voices) in families.entries.sortedByDescending { it.value.first().severityRank() }) {
        val lead = voices.first()
        val rank = lead.severityRank()
        val mark = lineages[key]
        // Dopo la fine di cio' che si e' annunciato a quel livello, un'altra finestra uguale e' una notizia.
        val again = mark?.rankUntilMillis?.let { it <= nowMillis && rank == mark.rank && (lead.onsetMillis ?: 0L) >= it } == true
        val rings = mark == null || rank > mark.rank || again
        val notification = notificationOf(voices, key, quiet = !rings)
        val shown = notification.fingerprint()
        val now = OfficialLineageMark(
          rank = rank,
          untilMillis = voices.maxOf { officialMemoryUntil(it, nowMillis) },
          notificationId = mark?.notificationId,
          // Tutte le finestre di quel livello sono nella stessa notifica: il livello dura fino all'ultima.
          rankUntilMillis = voices.filter { it.severityRank() == rank }.map { it.expiresMillis }.let { ends -> if (null in ends) null else ends.maxOf { it!! } },
          shown = shown,
          area = area ?: mark?.area,
        )
        if (rings && announced < MAX_OFFICIAL_PER_ROUND && (lead.isSafetyCritical || !(inQuietHours || inSnooze))) {
          announced++
          planned += PlannedNotification(notification, LedgerMutation.OfficialAlertSent(voices.map { it.id }, key, now))
        } else if (mark != null) {
          // Silenzio. Ma la tendina, se la notifica c'e' ancora, deve dire quello che vale adesso: livello sceso, scadenza
          // allungata o accorciata, inizio, una finestra in piu'. Chi l'ha chiusa non la rivede.
          val silent = notification.copy(urgency = NotificationUrgency.INFO, onlyAlertOnce = true)
          // Se avrebbe dovuto suonare e aspetta, il livello annunciato resta quello: suonera' dopo.
          val kept = if (rings) mark.copy(shown = shown, area = now.area, missedAtMillis = null, withdrawn = null) else now
          if (mark.withdrawn == true) {
            restored += PlannedNotification(silent, LedgerMutation.OfficialAlertSent(if (rings) emptyList() else voices.map { it.id }, key, kept))
            continue
          }
          if (mark.shown != shown) refreshed += silent
          lineages = lineages + (key to kept)
          if (!rings) knownIds = (knownIds - voices.map { it.id }.toSet() + voices.map { it.id }).takeLast(NotificationLedger.MAX_OFFICIAL_IDS)
        }
      }
      baseLedger = baseLedger.copy(officialAlertIds = knownIds, officialLineages = lineages)
    }

    val projectedLedger = planned.fold(baseLedger) { acc, item -> item.applyToLedger(acc) }
    return AlertDecision(
      notifications = planned.map { it.notification },
      cancelNowcastAlert = cancelNowcast,
      ledger = projectedLedger,
      baseLedger = baseLedger,
      planned = planned,
      cancelPrecipitationAlert = cancelPrecipitation,
      cancelOfficialNotificationIds = cancelOfficialIds.distinct(),
      refreshed = refreshed,
      withdrawn = withdrawn,
      restored = restored,
    )
  }
}
