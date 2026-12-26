package dev.pampa.fluidweather.core.model

import java.time.Instant
import java.time.ZoneId

/**
 * I quattro canali Android del piano (§1, "Notifiche"), coi loro default. Gli id sono stabili:
 * Android li usa per ricordare le scelte dell'utente nelle impostazioni di sistema, e cambiarli
 * significherebbe azzerarle.
 */
enum class NotificationChannelKind(
  val id: String,
  val defaultEnabled: Boolean,
  /** Importanza alta = suono e heads-up; altrimenti default (suono, niente heads-up). */
  val highImportance: Boolean,
) {
  NOWCAST_ALERT(
    id = "nowcast-alert",
    defaultEnabled = true,
    highImportance = true,
  ),
  PRECIPITATION(
    id = "precipitation",
    defaultEnabled = true,
    highImportance = false,
  ),
  OFFICIAL_ALERTS(
    id = "official-alerts",
    defaultEnabled = false,
    highImportance = true,
  ),
  DAILY_SUMMARY(
    id = "daily-summary",
    defaultEnabled = false,
    highImportance = false,
  ),
}

/** Le scelte dell'utente sui canali; i default sono quelli della tabella del piano. */
data class NotificationSettings(
  val nowcastAlert: Boolean = NotificationChannelKind.NOWCAST_ALERT.defaultEnabled,
  val precipitation: Boolean = NotificationChannelKind.PRECIPITATION.defaultEnabled,
  val officialAlerts: Boolean = NotificationChannelKind.OFFICIAL_ALERTS.defaultEnabled,
  val dailySummary: Boolean = NotificationChannelKind.DAILY_SUMMARY.defaultEnabled,
  /** L'ora del riepilogo, scelta dall'utente: le 7:30 sono "prima di uscire". */
  val summaryHour: Int = 7,
  val summaryMinute: Int = 30,
  /** Fascia silenziosa per le notifiche ordinarie (non blocca mai allerte ufficiali Severe/Extreme). */
  val quietHoursEnabled: Boolean = false,
  val quietStartHour: Int = 22,
  val quietEndHour: Int = 7,
  /** Budget giornaliero massimo di interruzioni ordinarie (pioggia/nowcast/momenti); 0 = illimitato. */
  val dailyOrdinaryBudget: Int = DEFAULT_DAILY_ORDINARY_BUDGET,
  /** Momenti contestuali in background (silenziosi nei giorni calmi). */
  val routineMoments: Boolean = true,
  /**
   * Feedback adattivo utente ("Troppo frequente" incrementa 0..3 alzando soglia e prudenza;
   * "Utile" riporta verso 0).
   */
  val tooFrequentBias: Int = 0,
) {
  fun enabled(kind: NotificationChannelKind): Boolean = when (kind) {
    NotificationChannelKind.NOWCAST_ALERT -> nowcastAlert
    NotificationChannelKind.PRECIPITATION -> precipitation
    NotificationChannelKind.OFFICIAL_ALERTS -> officialAlerts
    NotificationChannelKind.DAILY_SUMMARY -> dailySummary
  }

  /** Vero se l'ora locale [localHour] (0..23) ricade nella fascia silenziosa configurata. */
  fun isQuietHour(localHour: Int): Boolean {
    if (!quietHoursEnabled) return false
    val h = localHour.coerceIn(0, 23)
    val start = quietStartHour.coerceIn(0, 23)
    val end = quietEndHour.coerceIn(0, 23)
    if (start == end) return false
    return if (start < end) h in start until end else (h >= start || h < end)
  }

  companion object {
    const val DEFAULT_DAILY_ORDINARY_BUDGET = 2
    const val MAX_TOO_FREQUENT_BIAS = 3
  }
}

/**
 * Cosa e' gia' stato detto: la memoria che impedisce di ripetersi. Vive su disco perche' il
 * ciclo gira in un processo che puo' nascere e morire fra una passata e l'altra.
 */
data class NotificationLedger(
  /** L'ultima allerta del barometro: quando, con che probabilita', e se e' ancora in piedi. */
  val nowcastAlertAtMillis: Long? = null,
  val nowcastAlertProbability: Double? = null,
  val nowcastAlertActive: Boolean = false,
  /** Fin quando vale l'avviso del barometro in tendina: si aggiorna in silenzio insieme alla finestra. */
  val nowcastShownUntilMillis: Long? = null,
  val nowcastShownWindow: String? = null,
  /** L'inizio e la fine di precipitazione gia' annunciati (ora dell'evento, non dell'avviso). */
  val precipitationOnsetMillis: Long? = null,
  val precipitationEndMillis: Long? = null,
  /** L'ultimo ciclo che ha visto piovere (o la pioggia probabile), finche' non si arriva all'asciutto; null = non piove. */
  val rainOpenAtMillis: Long? = null,
  /** La fine di quella pioggia e' gia' stata detta: se cambia si corregge in silenzio, non si annuncia di nuovo. */
  val rainEndSaid: Boolean = false,
  /** Che pioggia era: quando ha smesso la previsione parla gia' della prossima. */
  val rainKind: WeatherKind? = null,
  /** L'ultimo avviso d'inizio: finche' e' in tendina segue lo schermo in silenzio. */
  val rainOnset: OnsetNotice? = null,
  /** Gli identificativi delle allerte ufficiali gia' notificate, dalla piu' vecchia. */
  val officialAlertIds: List<String> = emptyList(),
  /** Il giorno (epoch day locale) dell'ultimo riepilogo inviato. */
  val summaryEpochDay: Long? = null,
  /** Scatto che Android ha respinto: si aspetta il permesso, senza risvegliare il telefono. */
  val summaryBlockedAtMillis: Long? = null,
  /** L'ultimo ciclo in background: quando e cosa ha fatto, per la diagnostica. */
  val lastCycleAtMillis: Long? = null,
  val lastCycleNote: String? = null,
  /** Dove ha lavorato quel ciclo (chiave dell'istantanea meteo, o [NO_PLACE]); null = non si sa ancora. */
  val lastCyclePlaceKey: String? = null,
  /** L'ultima pulizia degli archivi arrivata in fondo: se ne fa una al giorno. */
  val archivesPrunedAtMillis: Long? = null,
  /**
   * Famiglie di allerte ufficiali gia' annunciate ([OfficialAlert.lineageKey] -> gravita' e scadenza):
   * un `Update` della stessa famiglia con gravita' uguale o minore non suona di nuovo, un'escalation si'.
   */
  val officialLineages: Map<String, OfficialLineageMark> = emptyMap(),
  /** L'ultimo giro non ha potuto dire se nel suo posto ci sono allerte ufficiali. */
  val officialAlertsUnverified: Boolean = false,
  /** Contatore giornaliero di interruzioni ordinarie gia' consegnate (budget max 2/giorno). */
  val ordinarySentEpochDay: Long? = null,
  val ordinarySentCount: Int = 0,
  /** Stato dell'episodio pioggia con isteresi (ingresso ~70%, uscita <40% per almeno 20 minuti). */
  val rainEpisodeActive: Boolean = false,
  /** Da quando (UTC) le letture sono asciutte senza interruzioni, per l'uscita dall'episodio. */
  val rainEpisodeClearSinceMillis: Long? = null,
  val rainEpisodeEtaMillis: Long? = null,
  /** Di quale posto e' la memoria della pioggia qui sopra; non cambia nei giri senza posto. */
  val rainPlaceKey: String? = null,
  /** L'unico avviso in tendina, indipendente dal posto dell'ultimo giro. Null nei registri vecchi. */
  val rainTrayPlaceKey: String? = null,
  /** L'ultimo giro che ha potuto guardare la pioggia di quel posto: quelli senza posizione o senza dati non contano. */
  val rainSeenAtMillis: Long? = null,
  /** La stessa memoria per gli altri posti: tornandoci la si ritrova. */
  val rainElsewhere: Map<String, RainMemory> = emptyMap(),
  /** Chiavi delle occorrenze routine gia' notificate (`routineId@startMillis`). */
  val routineNotifiedKeys: List<String> = emptyList(),
  /** Posticipo manuale ("Posticipa") delle notifiche ordinarie fino a questo istante UTC. */
  val snoozedUntilMillis: Long? = null,
  /** Temperatura massima del riepilogo del giorno precedente per il confronto "Oggi vs ieri". */
  val lastSummaryMaxTempC: Double? = null,
  val lastSummaryMaxTempDay: Long? = null,
  /** Il posto (chiave dell'istantanea meteo) di quella massima: il confronto con ieri vale solo nello stesso posto. */
  val lastSummaryPlaceKey: String? = null,
) {
  /**
   * La memoria della pioggia vale nel suo posto: quella annunciata a Roma non deve zittire quella di qui, e
   * tornando qui la stessa pioggia non deve suonare di nuovo. Una pioggia ancora aperta che nessuno guarda da
   * [RAIN_OPEN_MILLIS] e' finita chissa' quando: tenerla aperta zittirebbe la prossima. [samePlace] dice se due chiavi sono
   * lo stesso posto: quella del GPS porta le coordinate, e in viaggio il telefono arriva altrove.
   */
  fun forPlace(placeKey: String, nowMillis: Long, samePlace: (String, String) -> Boolean = { a, b -> a == b }): NotificationLedger {
    // Un registro scritto prima di [rainPlaceKey] conosce solo il posto dell'ultimo giro.
    val known = rainPlaceKey ?: lastCyclePlaceKey?.takeIf { it != NO_PLACE } ?: placeKey
    val here = samePlace(known, placeKey)
    val back = rainElsewhere.keys.lastOrNull { samePlace(it, placeKey) }
    val left = (if (rainPlaceKey == null) rain.saidByOldApp(lastCycleAtMillis) else rain).copy(seenAtMillis = rainSeenAtMillis ?: lastCycleAtMillis)
    return with((if (here) left else back?.let(rainElsewhere::get) ?: RainMemory()).stillOpenAt(nowMillis)).copy(
      rainPlaceKey = placeKey,
      // Se il registro vecchio ricorda piu' avvisi non si indovina quale sia rimasto in tendina.
      rainTrayPlaceKey = rainTrayPlaceKey ?: (rainElsewhere + (known to left))
        .filterValues { it.onset?.shown != null || it.endMillis != null }.keys.singleOrNull() ?: NO_PLACE,
      rainElsewhere = if (here) rainElsewhere else {
        (rainElsewhere - setOfNotNull(back, known) + (known to left)).entries.toList().takeLast(MAX_RAIN_PLACES).associate { it.key to it.value }
      },
    )
  }

  private val rain: RainMemory
    get() = RainMemory(
      precipitationOnsetMillis, precipitationEndMillis, rainEpisodeActive, rainEpisodeClearSinceMillis, rainEpisodeEtaMillis,
      rainOpenAtMillis, rainSeenAtMillis, rainEndSaid, rainKind, rainOnset,
    )

  private fun with(rain: RainMemory) = copy(
    precipitationOnsetMillis = rain.onsetMillis,
    precipitationEndMillis = rain.endMillis,
    rainOpenAtMillis = rain.openAtMillis,
    rainEndSaid = rain.endSaid,
    rainSeenAtMillis = rain.seenAtMillis,
    rainEpisodeActive = rain.episodeActive,
    rainEpisodeClearSinceMillis = rain.episodeClearSinceMillis,
    rainEpisodeEtaMillis = rain.episodeEtaMillis,
    rainKind = rain.kind,
    rainOnset = rain.onset,
  )

  /**
   * Cio' che il registro ricorda «di domani» e' di quando il telefono era avanti: adesso non e' successo, e fino a quel giorno
   * zittirebbe gli avvisi. Le allerte ufficiali restano, le loro date sono dei servizi: si dimentica solo il controllo che non
   * le ha trovate, o per toglierle si aspetterebbe quel giorno. [nowcastAlertActive] pure resta, l'avviso e' ancora in tendina.
   */
  fun asOf(nowMillis: Long, zone: ZoneId): NotificationLedger {
    val epochDay = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate().toEpochDay()
    fun Long?.within(aheadMillis: Long) = this?.takeIf { it <= nowMillis + aheadMillis + DataAge.CLOCK_SKEW_MILLIS }
    fun RainMemory.known(): RainMemory {
      val eta = episodeEtaMillis.within(RAIN_AHEAD_MILLIS)
      val end = endMillis.within(RAIN_END_AHEAD_MILLIS)
      val open = openAtMillis.within(0L)
      return RainMemory(
        onsetMillis.within(RAIN_AHEAD_MILLIS), end, episodeActive && (episodeEtaMillis == null || eta != null),
        episodeClearSinceMillis.within(0L), eta, open, seenAtMillis.within(0L), endSaid && (endMillis == null || end != null),
        kind.takeIf { open != null }, onset?.takeIf { it.atMillis.within(RAIN_END_AHEAD_MILLIS) != null },
      )
    }
    val alertAt = nowcastAlertAtMillis.within(0L)
    return with(rain.known()).copy(
      rainElsewhere = rainElsewhere.mapValues { it.value.known() },
      officialLineages = officialLineages.mapValues { (_, mark) -> mark.copy(missedAtMillis = mark.missedAtMillis.within(0L)) },
      nowcastAlertAtMillis = alertAt,
      nowcastAlertProbability = nowcastAlertProbability.takeIf { alertAt != null },
      nowcastShownUntilMillis = nowcastShownUntilMillis.within(NOWCAST_AHEAD_MILLIS),
      summaryEpochDay = summaryEpochDay?.takeIf { it <= epochDay },
      ordinarySentEpochDay = ordinarySentEpochDay?.takeIf { it <= epochDay },
      lastSummaryMaxTempDay = lastSummaryMaxTempDay?.takeIf { it <= epochDay },
      lastCycleAtMillis = lastCycleAtMillis.within(0L),
      routineNotifiedKeys = routineNotifiedKeys.filter { it.substringAfterLast('@').toLongOrNull().within(RAIN_AHEAD_MILLIS) != null },
      snoozedUntilMillis = snoozedUntilMillis.within(SNOOZE_MILLIS),
    )
  }

  companion object {
    /** Con quanto anticipo al massimo si parla di una pioggia o di un momento, e quanto dura un avviso del barometro. */
    private const val RAIN_AHEAD_MILLIS = 2 * 3_600_000L
    /** La fine e l'inizio gia' detti si seguono mentre slittano, fin dove guarda la previsione della pioggia. */
    private const val RAIN_END_AHEAD_MILLIS = 6 * 3_600_000L
    private const val NOWCAST_AHEAD_MILLIS = 6 * 3_600_000L

    /** «Posticipa». */
    const val SNOOZE_MILLIS = 30 * 60_000L

    /** Oltre questi identificativi si dimenticano i piu' vecchi: le allerte scadono comunque. */
    const val MAX_OFFICIAL_IDS = 60
    const val MAX_ROUTINE_KEYS = 40
    const val MAX_RAIN_PLACES = 4
    const val RAIN_OPEN_MILLIS = 3 * 3_600_000L
    /** Quanto indietro una pioggia annunciata dalla 2.1.3 e' ancora quella che cade adesso: oltre mezza giornata non si sa piu'. */
    const val OLD_RAIN_MILLIS = 12 * 3_600_000L
    /** Un ciclo senza posizione ne' localita' salvate. */
    const val NO_PLACE = "none"
  }
}

/**
 * Quanto era sicura una pioggia quando la si e' annunciata; [STRONG] = da [RainLevels.STRONG_MM], [HEAVIER] = lo stesso, ma si era gia'
 * detta [LIKELY]. [HEARD] = annunciata dalla 2.1.3, che non lo scriveva: lo decide il primo giro che vede il cielo.
 */
enum class OnsetWord { POSSIBLE, LIKELY, STRONG, HEAVIER, HEARD }

/** Un avviso d'inizio gia' dato. */
data class OnsetNotice(
  /** Com'e' suonata, non com'e' in tendina adesso: una forte e' una notizia per chi ha sentito solo di una debole (D-27). */
  val word: OnsetWord,
  /** L'ora d'inizio scritta in tendina. */
  val atMillis: Long,
  /** L'impronta di cio' che c'e' scritto; null se li' adesso c'e' altro (la fine) o piu' niente. */
  val shown: Int?,
)

/** Che pioggia si e' gia' annunciata in un posto: gli stessi campi di [NotificationLedger]. */
data class RainMemory(
  val onsetMillis: Long? = null,
  val endMillis: Long? = null,
  val episodeActive: Boolean = false,
  val episodeClearSinceMillis: Long? = null,
  val episodeEtaMillis: Long? = null,
  val openAtMillis: Long? = null,
  /** L'ultimo giro che ha guardato la pioggia in quel posto. */
  val seenAtMillis: Long? = null,
  val endSaid: Boolean = false,
  val kind: WeatherKind? = null,
  val onset: OnsetNotice? = null,
) {
  /**
   * Fino alla 2.1.3 di una pioggia annunciata restavano solo l'ora d'inizio e quella della fine, se detta. Chi aggiorna mentre
   * piove l'ha gia' sentita: senza il resto il primo giro la annuncerebbe da capo, e non ne direbbe piu' la fine. Qui si segna
   * soltanto che si e' sentita: se piove davvero, e quanto forte, dal registro non si sa.
   */
  internal fun saidByOldApp(lastCycleMillis: Long?): RainMemory {
    val began = onsetMillis?.takeIf { onset == null && openAtMillis == null } ?: return this
    if (lastCycleMillis == null || lastCycleMillis - began > NotificationLedger.OLD_RAIN_MILLIS) return this
    val end = endMillis?.takeIf { it > began }
    if (end != null && end <= lastCycleMillis) return this
    return copy(endSaid = end != null, onset = OnsetNotice(OnsetWord.HEARD, began, shown = null))
  }

  /** Inizio e fine sono ore precise e valgono sempre; una pioggia in corso vale solo se la si e' vista da poco. */
  internal fun stillOpenAt(nowMillis: Long): RainMemory {
    val seen = maxOf(seenAtMillis ?: return this, episodeEtaMillis ?: Long.MIN_VALUE)
    if (nowMillis - seen <= NotificationLedger.RAIN_OPEN_MILLIS) return this
    return copy(episodeActive = false, episodeClearSinceMillis = null, episodeEtaMillis = null, openAtMillis = null, endSaid = false)
  }
}

/**
 * La gravita' mostrata in tendina per una famiglia di allerte e fin quando ricordarla (UTC).
 *
 * [notificationId] e' l'id in tendina ereditato da una versione precedente dell'app, che numerava le
 * allerte per identificativo e non per famiglia: la famiglia continua su quella notifica invece di
 * affiancargliene un'altra. Null = l'id della chiave della famiglia.
 */
data class OfficialLineageMark(
  val rank: Int,
  val untilMillis: Long,
  val notificationId: Int? = null,
  /** Quando finisce la voce che ha dato [rank]: da li' in poi un livello piu' basso e' il seguito previsto, non un rientro. */
  val rankUntilMillis: Long? = null,
  /** L'impronta di cio' che c'e' in tendina: se cambia (scadenza, inizio, testo) la si aggiorna in silenzio. */
  val shown: Int? = null,
  /** L'area dell'ultimo controllo che l'ha trovata: solo un controllo di quell'area puo' dire che non c'e' piu'. */
  val area: String? = null,
  /** Il primo controllo riuscito che non l'ha trovata; il feed puo' sbagliare un giro, e si toglie solo al secondo. */
  val missedAtMillis: Long? = null,
  /** Tolta dalla tendina perche' non c'era piu'. True se era li': se torna, torna; false se l'aveva gia' chiusa chi legge. */
  val withdrawn: Boolean? = null,
)

/** Un'azione interattiva della notifica (mappata su `FluidNotifyAction` da `SystemNotifier`). */
data class NotificationActionSpec(
  val key: String,
  val label: String,
  val opensApp: Boolean = false,
)

/** Una notifica pronta da consegnare: chi la consegna (sistema o banner in-app) decide come. */
data class AppNotification(
  val channel: NotificationChannelKind,
  /** Stabile per canale, cosi' un aggiornamento sostituisce la precedente invece di affiancarla. */
  val id: Int,
  val title: String,
  val text: String,
  val bigText: String? = null,
  /** Quanto stringe: il banner in-app la traduce in un feedback tattile, il resto la ignora. */
  val urgency: NotificationUrgency = NotificationUrgency.INFO,
  /** Destinazione deep-link opzionale (`fluidweather://open/...`), altrimenti default del canale. */
  val openDeepLink: String? = null,
  /** Azioni rapide della notifica (max 3 su Android). */
  val actions: List<NotificationActionSpec> = emptyList(),
  /** Vero se porta testo personale (il nome di una routine): nascosto a telefono bloccato. */
  val sensitive: Boolean = false,
  /**
   * Vero per aggiornare in silenzio la notifica gia' in tendina con lo stesso [id] (un'allerta che
   * rientra da arancione a giallo): suona solo se non c'era.
   */
  val onlyAlertOnce: Boolean = false,
  /** Quando smette di essere vera (UTC): da li' in poi la tendina la toglie. Null = resta finche' la si chiude. */
  val expiresAtMillis: Long? = null,
  /**
   * Che cosa diventa da sola a [nextAtMillis], in silenzio: due finestre della stessa allerta stanno in una notifica,
   * e alla fine della prima la tendina deve dire la seconda, non restare vuota. [expiresAtMillis] e' la fine dell'ultima.
   */
  val next: AppNotification? = null,
  val nextAtMillis: Long? = null,
)

/**
 * Il peso di una notifica per chi la fa sentire, non per chi la legge (fase 20): una
 * precipitazione in arrivo e' una [WATCH], l'allerta del barometro un [ALARM], la fine della
 * pioggia un [CLEAR]. [INFO] non vibra: il riassunto del giorno non deve svegliare nessuno.
 */
enum class NotificationUrgency { INFO, WATCH, ALARM, CLEAR }

enum class OfficialAlertSource(val label: String) {
  NWS("National Weather Service (NOAA)"),
  /** La dicitura che chiedono i termini di MeteoAlarm (§5) a chi ne ridistribuisce gli avvisi in piu' paesi. */
  METEOALARM("EUMETNET – MeteoAlarm"),
}

/**
 * I livelli di Meteoalarm col loro colore, uno solo per app, orologio e cartolina. Le tinte sono quelle
 * di Meteoalarm schiarite quanto basta per leggersi sul vetro scuro; [GREEN] vuol dire «niente da temere».
 */
enum class OfficialAlertLevel(val argb: Long, internal val rank: Int) {
  GREEN(0xFF6FD58C, 1),
  YELLOW(0xFFFFD60A, 2),
  ORANGE(0xFFFF9F0A, 3),
  RED(0xFFFF6961, 4),
}

/** I pericoli di Meteoalarm, dalla parola che il feed scrive nel titolo («Orange [title] Warning issued for…»). */
enum class OfficialAlertHazard(internal val title: String) {
  WIND("Wind"),
  SNOW_ICE("Snow-ice"),
  THUNDERSTORM("Thunderstorm"),
  FOG("Fog"),
  HIGH_TEMPERATURE("High-temperature"),
  LOW_TEMPERATURE("Low-temperature"),
  COASTAL_EVENT("Coastalevent"),
  FOREST_FIRE("Forest-fire"),
  AVALANCHE("Avalanches"),
  RAIN("Rain"),
  FLOOD("Flooding"),
  RAIN_FLOOD("Rain-flood"),
  MARINE("Marine-hazard"),
  DROUGHT("Drought"),
}

/**
 * Un'allerta ufficiale cosi' com'e' stata emessa: testo non reinterpretato, fonte in chiaro.
 * [id] e' l'identificativo del servizio, stabile per la vita dell'avviso.
 */
data class OfficialAlert(
  val id: String,
  val source: OfficialAlertSource,
  val event: String,
  val severity: String?,
  val headline: String?,
  val description: String?,
  val instruction: String?,
  val areaDescription: String?,
  val sender: String?,
  val onsetMillis: Long?,
  val expiresMillis: Long?,
  val link: String?,
  /** Tipo messaggio CAP 1.2 (`Alert`, `Update`, `Cancel`). */
  val msgType: String? = null,
  /** Identificativi CAP sostituiti o cancellati da questo avviso (`references`). */
  val references: List<String> = emptyList(),
  /** Geocodici ufficiali (es. `EMMA_ID`, `UGC`, `SAME`, `FIPS`). */
  val geocodes: Map<String, String> = emptyMap(),
  /** Quando il servizio l'ha emessa (`sent`): i termini di MeteoAlarm chiedono di mostrarlo. */
  val sentMillis: Long? = null,
) {
  /**
   * Il titolo che Meteoalarm compone uguale per tutti i paesi. Serve accanto a `severity`: nei feed veri
   * un'allerta arancione arriva anche con `Moderate`, e una verde («niente da temere») pure.
   */
  private val meteoalarmTitle: MatchResult?
    get() = headline?.takeIf { source == OfficialAlertSource.METEOALARM }?.let(METEOALARM_TITLE::find)

  private val titleLevel: OfficialAlertLevel?
    get() = meteoalarmTitle?.let { OfficialAlertLevel.valueOf(it.groupValues[1].uppercase()) }

  /** Il pericolo come lo classifica Meteoalarm; null per NWS o per una parola nuova: vale [event]. */
  val hazard: OfficialAlertHazard?
    get() = meteoalarmTitle?.let { match ->
      OfficialAlertHazard.entries.firstOrNull { it.title.equals(match.groupValues[2], ignoreCase = true) }
    }

  /** Il livello da mostrare: senza una gravita' dichiarata vale il piu' basso dei tre, mai «niente da temere». */
  val level: OfficialAlertLevel
    get() = when (severityRank()) {
      4 -> OfficialAlertLevel.RED
      3 -> OfficialAlertLevel.ORANGE
      else -> titleLevel ?: OfficialAlertLevel.YELLOW
    }

  /**
   * Rango numerico di gravita' CAP: Extreme=4, Severe=3, Moderate=2, Minor=1, Unknown=0. Fra `severity` e
   * il colore del titolo vale il piu' grave, tranne il verde, che smentisce la gravita'.
   */
  fun severityRank(): Int {
    val declared = when (severity?.trim()?.lowercase()) {
      "extreme", "red", "rosso" -> 4
      "severe", "orange", "arancione" -> 3
      "moderate", "yellow", "giallo" -> 2
      "minor", "green", "verde" -> 1
      else -> 0
    }
    return when (val title = titleLevel) {
      null -> declared
      OfficialAlertLevel.GREEN -> title.rank
      else -> maxOf(title.rank, declared)
    }
  }

  /** Vero per allerte di sicurezza critica (`Severe`/`Extreme`) che scavalcano budget e quiet hours. */
  val isSafetyCritical: Boolean get() = severityRank() >= 3

  /**
   * La «famiglia» dell'allerta Meteoalarm: stessa fonte, stessa area (geocodice EMMA se c'e', altrimenti il nome),
   * stesso pericolo a prescindere dal colore, e stesso giorno d'inizio (UTC). Meteoalarm riemette ogni
   * avviso come `Update` con un identificativo nuovo ("Yellow Wind Warning" -> "Orange Wind Warning"):
   * l'id cambia, la famiglia no. Lo stesso pericolo per un altro giorno e' invece un avviso a se'.
   *
   * Il pericolo e' [hazard] piu' cio' che il testo dell'evento aggiunge, senza le parole della gravita': quelle cambiano
   * con un aggravamento (Spagna, Francia, Grecia: "Moderate wind warning" -> "Severe wind warning"), il resto dice che
   * e' un altro pericolo. «Snow-ice» ne contiene parecchi: neve e strade ghiacciate, pedoni e traffico (Finlandia).
   */
  fun lineageKey(): String {
    // NWS porta `references` veri e, nella stessa contea, piu' avvisi distinti dello stesso tipo (due
    // fiumi, due Flood Warning): la famiglia e' la catena dei riferimenti, non area + pericolo. Il parser
    // mette i riferimenti dal piu' vecchio, quindi la chiave e' la radice della catena.
    if (source != OfficialAlertSource.METEOALARM) return chainKey(references.firstOrNull() ?: id)
    return areaKey(hazard?.let { listOfNotNull(it.name.lowercase(), dangerWords(it)).joinToString(" ") } ?: eventWords())
  }

  /** Cio' che [event] dice in piu' di [hazard] e del livello; null se niente. Dopo «with» ci sono gli effetti, non il pericolo. */
  private fun dangerWords(hazard: OfficialAlertHazard): String? {
    val known = hazard.title.lowercase().split('-').flatMap { listOf(it, it + "s") } + LEVEL_WORDS
    return event.lowercase().substringBefore(" with ").split(NOT_LETTERS).filter { it.isNotEmpty() && it !in known }
      .joinToString(" ").ifEmpty { null }
  }

  private fun areaKey(hazard: String): String {
    val area = clean((geocodes["EMMA_ID"] ?: areaDescription).orEmpty().lowercase())
    val onsetDay = onsetMillis?.let { Math.floorDiv(it, 86_400_000L) }?.toString().orEmpty()
    return "${source.name}|$area|$hazard|$onsetDay"
  }

  private fun eventWords(): String = clean(event.lowercase())
    .split(LINEAGE_SEPARATORS)
    .filter { it.isNotBlank() && it !in LINEAGE_LEVEL_WORDS }
    .joinToString(" ")
    .ifEmpty { clean(event.lowercase()) }

  /**
   * Le chiavi sotto cui la famiglia puo' essere gia' nota: [lineageKey], per Meteoalarm quella col testo
   * dell'evento (cosi' la chiamavano le versioni precedenti) e, per le catene con riferimenti
   * (NWS), una per l'allerta stessa e per ogni riferimento. Un `Update` che elenca i riferimenti in un
   * altro ordine ritrova cosi' la famiglia gia' annunciata, purche' ne citi la radice (NWS cita di norma
   * tutta la catena): il registro conserva la chiave della radice, non quella di ogni anello intermedio.
   */
  fun lineageKeyCandidates(): List<String> {
    val own = lineageKey()
    if (source == OfficialAlertSource.METEOALARM) return listOf(own, areaKey(eventWords())).distinct()
    return (listOf(own) + (references + id).filter { it.isNotBlank() }.map { chainKey(it) }).distinct()
  }

  private fun chainKey(identifier: String) = "${source.name}|${clean(identifier)}"

  private companion object {
    /** Il registro salva le famiglie in righe `chiave<TAB>...`: niente separatori ne' caratteri invisibili dentro. */
    fun clean(text: String) = text.replace(LINEAGE_UNSAFE, " ").trim()

    val METEOALARM_TITLE = Regex("^(Green|Yellow|Orange|Red) (\\S+) Warning\\b", RegexOption.IGNORE_CASE)
    val LINEAGE_SEPARATORS = Regex("[\\s\\-–—:,]+")
    val LINEAGE_UNSAFE = Regex("[\\p{Cc}\\p{Cf}|]+")
    val NOT_LETTERS = Regex("[^\\p{L}]+")

    /** Le parole che nei feed veri (36 paesi, 21/12/2026) dicono quanto e' forte, non che cosa e'. */
    val LEVEL_WORDS = setOf(
      "green", "yellow", "orange", "red", "minor", "moderate", "severe", "extreme", "extremely", "major", "significant",
      "light", "strong", "heavy", "dangerous", "violent", "level", "gale", "storm", "hurricane", "force",
      "warning", "warnings", "event", "related", "impact", "for", "of", "the", "and",
    )
    /** I livelli scritti nell'evento (colori Meteoalarm in inglese e italiano): cambiano con l'escalation. */
    val LINEAGE_LEVEL_WORDS = setOf(
      "green", "yellow", "orange", "red", "amber",
      "verde", "gialla", "giallo", "arancione", "rossa", "rosso",
    )
  }

  fun isActive(nowMillis: Long): Boolean = expiresMillis == null || expiresMillis > nowMillis
}
