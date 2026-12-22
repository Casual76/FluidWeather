package dev.pampa.fluidweather.core.ai.tools

import dev.antigravity.fluidengine.ai.tools.Args.double
import dev.antigravity.fluidengine.ai.tools.Args.str
import dev.antigravity.fluidengine.ai.tools.Schema
import dev.antigravity.fluidengine.ai.tools.ToolCard
import dev.antigravity.fluidengine.ai.tools.ToolError
import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolFreshness
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.ai.tools.ToolResultDetails
import dev.antigravity.fluidengine.ai.tools.ToolText
import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.ai.data.WeatherPlaceResolver
import dev.pampa.fluidweather.core.model.ActivityDayOutlook
import dev.pampa.fluidweather.core.model.ActivityWindow
import dev.pampa.fluidweather.core.model.ActivityWindows
import dev.pampa.fluidweather.core.model.CloudLevel
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.DataFreshness
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.OutdoorActivity
import dev.pampa.fluidweather.core.model.WindLevel
import dev.pampa.fluidweather.core.model.WindowDay
import dev.pampa.fluidweather.core.model.WindowFact
import dev.pampa.fluidweather.core.model.WindowLimit
import dev.pampa.fluidweather.core.model.WindowQuality
import dev.pampa.fluidweather.core.model.hourContaining
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.strings.R
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Ondata 2c-4b · R36 FW-06 · `quando_conviene`: «Quando conviene andare in bici?». La finestra migliore di oggi e di
 * domani per un'attivita' all'aperto, con lo stesso modello dei «Momenti» del Laboratorio (2c-4a, [ActivityWindows]) sulle
 * ore fuse del posto: corsa, bici, bucato steso, foto all'ora d'oro, stelle. Se nessuna ora va bene lo dice, col motivo
 * piu' frequente; se mancano le ore di un giorno non inventa niente.
 *
 * La scheda e' `weather/window` della finestra del giorno chiesto (o della prima che c'e'), con `endDate` quando passa la
 * mezzanotte, e apre la pagina della Home giusta: le ore, il sole per l'ora d'oro, la luna per le stelle (FW-05). Rete:
 * al piu' l'istantanea del posto, come gli altri strumenti sul tempo di un posto.
 */
class ActivityWindowTool(private val resolver: WeatherPlaceResolver) : WeatherTool() {
  override val name = "quando_conviene"
  override val group = ToolGroup.HOURLY
  override val description = "Quando conviene un'attivita' all'aperto oggi o domani: corsa, bici, bucato steso, foto all'ora d'oro, stelle. " +
    "Da' la finestra migliore con gli orari, com'e' il tempo in quelle ore e cosa la limita; se non c'e' un'ora buona lo dice, col motivo."
  override val parameters = Schema.obj(
    Schema.placeParams(
      "attivita" to Schema.str("l'attivita'", ACTIVITY_IDS.keys.toList()),
      "giorno" to Schema.str("oggi o domani; vuoto per tutti e due", listOf("oggi", "domani")),
    ),
    required = listOf("attivita"),
  )

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    // Gli argomenti del modello non tornano mai nel testo: si dice cosa vale, non cosa e' arrivato.
    val activity = activityOf(args.str("attivita"))
      ?: return ToolOutput.error("attivita' non riconosciuta: usa una fra ${ACTIVITY_IDS.keys.joinToString(", ")}")
    val day = when (args.str("giorno")?.lowercase()) {
      null -> null
      "oggi", "today" -> WindowDay.TODAY
      "domani", "tomorrow" -> WindowDay.TOMORROW
      else -> return ToolOutput.error("giorno non riconosciuto: usa oggi o domani")
    }
    val place = resolver.resolveFromArgs(args, ctx.selected)
      ?: return ToolOutput.error(ToolPhrases.PLACE_NOT_FOUND.removePrefix("errore:").trim())
    val snapshot = resolver.snapshot(place) ?: return noData(ToolPhrases.NO_DATA, null)
    val local = ctx.atPlace(place, snapshot)
    val outlook = ActivityWindows.outlook(activity, snapshot.hoursAt(local.nowMillis), local.nowMillis, local.zone, place.latitude, place.longitude)
    val days = outlook.days.filter { day == null || it.day == day }
    val freshness = snapshotFreshness(snapshot, local.nowMillis)
    val missing = days.filter { it.best == null && !it.finished && it.limit == WindowLimit.NO_DATA }
    val activityName = local.activityName(activity)
    val text = ToolText.build {
      line(ToolPhrases.header(local, place, snapshot))
      line("attivita'", activityName)
      days.forEach { outlookDay -> line(dayLabel(activity, outlookDay.day), local.describe(outlookDay)) }
      line(
        "come si giudica",
        "ogni ora ha un punteggio dalla previsione (pioggia, temperatura percepita, vento e raffiche, UV; per il bucato umidita' e luce; " +
          "per l'ora d'oro e le stelle il sole, le nuvole e la luna); buona da 60 su 100, si puo' fare da 40",
      )
    }
    if (missing.size == days.size) return noData(text, freshness)
    val chosen = days.firstNotNullOfOrNull { it.best }
    val card = if (freshness.stale == true || chosen == null) null else windowCard(place, activityName, chosen, snapshot.hoursAt(local.nowMillis), local)
    return ToolOutput(
      text = text,
      result = ToolResultDetails(
        outcome = if (missing.isEmpty()) ToolOutcome.COMPLETED else ToolOutcome.PARTIAL,
        freshness = freshness,
        card = card,
      ),
    )
  }

  /** La scheda della finestra: le ore fuse che la toccano danno condizione, temperatura media e pioggia massima. */
  private fun windowCard(
    place: ResolvedPlace,
    activityName: String,
    window: ActivityWindow,
    hours: List<FusedHour>,
    ctx: ToolContext,
  ): ToolCard? {
    val inside = hours.filter { it.timestampMillis < window.endMillis && it.timestampMillis + HOUR_MILLIS > window.startMillis }
    // Votano solo le condizioni con un codice: UNKNOWN non deve vincere e dare `condition` senza `conditionCode`.
    val kind = inside.mapNotNull { it.kind?.takeIf { k -> WeatherToolCards.conditionCode(k) != null } }
      .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
    val temperature = inside.mapNotNull { it.value(FusionVariables.TEMPERATURE)?.takeIf(Double::isFinite) }.takeIf { it.isNotEmpty() }?.average()
    val rain = inside.mapNotNull { it.value(FusionVariables.PRECIP_PROBABILITY)?.takeIf(Double::isFinite) }.maxOrNull()
    return WeatherToolCards.weatherWindow(
      place = place.label,
      activity = activityName,
      startMillis = window.startMillis,
      endMillis = window.endMillis,
      zone = ctx.zone,
      condition = kind?.let { ctx.kindLabel(it) },
      kind = kind,
      temperatureC = temperature,
      rainProbabilityPercent = rain,
      note = ctx.windowNote(window),
      open = WeatherCardLinks.open(pageFor(window.activity), place),
    )
  }

  /** «oggi», «domani»; per le stelle la notte che comincia quel giorno. */
  private fun dayLabel(activity: OutdoorActivity, day: WindowDay): String = when {
    activity == OutdoorActivity.STARS && day == WindowDay.TODAY -> "stanotte"
    activity == OutdoorActivity.STARS -> "domani notte"
    day == WindowDay.TODAY -> "oggi"
    else -> "domani"
  }

  /** Un giorno in una riga: la finestra con gli orari e i fatti, o perche' non c'e'. */
  private fun ToolContext.describe(day: ActivityDayOutlook): String {
    val window = day.best
    return when {
      window != null -> {
        val quality = if (window.quality == WindowQuality.GOOD) "buona" else "si puo' fare"
        val from = if (window.startsNow) "da adesso" else "dalle ${timeLabel(window.startMillis)}"
        val endsOtherDay = Instant.ofEpochMilli(window.endMillis).atZone(zone).toLocalDate() !=
          Instant.ofEpochMilli(window.startMillis).atZone(zone).toLocalDate()
        val to = if (endsOtherDay) "alle ${dayTimeLabel(window.endMillis)}" else "alle ${timeLabel(window.endMillis)}"
        val limit = window.limit?.let { " · non ideale: ${limitText(it)}" } ?: ""
        "$quality $from $to (punteggio ${(window.score * 100).roundToInt()}/100) · ${factsText(window.facts)}$limit"
      }
      day.finished -> "per questo giorno e' finita: le ore utili sono passate"
      day.limit == WindowLimit.NO_DATA -> "nessuna previsione oraria per questo giorno (fuori dall'orizzonte dei servizi)"
      else -> "nessuna ora buona" + (day.limit?.let { ": ${limitText(it)}" } ?: "")
    }
  }

  private fun noData(text: String, freshness: ToolFreshness?): ToolOutput = ToolOutput(
    text = text,
    result = ToolResultDetails(
      outcome = ToolOutcome.ERROR,
      freshness = freshness,
      error = ToolError("no_data", "nessuna previsione oraria per il giorno chiesto", retryable = true),
    ),
  )

  companion object {
    private const val HOUR_MILLIS: Long = 3_600_000L

    /** I valori di `attivita`, con gli id stabili di [OutdoorActivity]. */
    internal val ACTIVITY_IDS: Map<String, OutdoorActivity> = linkedMapOf(
      "corsa" to OutdoorActivity.RUN,
      "bici" to OutdoorActivity.BIKE,
      "bucato" to OutdoorActivity.LAUNDRY,
      "ora_doro" to OutdoorActivity.GOLDEN_HOUR,
      "stelle" to OutdoorActivity.STARS,
    )

    /** Il nome che arriva, in italiano, in inglese o con l'id stabile dell'attivita'. */
    internal fun activityOf(raw: String?): OutdoorActivity? {
      val key = raw?.trim()?.lowercase()?.replace('\'', '_')?.replace(' ', '_') ?: return null
      ACTIVITY_IDS[key]?.let { return it }
      OutdoorActivity.entries.firstOrNull { it.id == key.replace('_', '-') }?.let { return it }
      return when (key) {
        "correre", "running", "jogging" -> OutdoorActivity.RUN
        "bicicletta", "cycling", "biking" -> OutdoorActivity.BIKE
        "bucato_steso", "stendere", "panni" -> OutdoorActivity.LAUNDRY
        "ora_d_oro", "golden_hour", "foto" -> OutdoorActivity.GOLDEN_HOUR
        "stars", "stargazing" -> OutdoorActivity.STARS
        else -> null
      }
    }

    /** La pagina della Home che mostra cio' che decide la finestra: le ore, il sole per l'ora d'oro, la luna per le stelle. */
    fun pageFor(activity: OutdoorActivity): WeatherCardPage = when (activity) {
      OutdoorActivity.RUN, OutdoorActivity.BIKE, OutdoorActivity.LAUNDRY -> WeatherCardPage.HOURLY
      OutdoorActivity.GOLDEN_HOUR -> WeatherCardPage.SUN
      OutdoorActivity.STARS -> WeatherCardPage.MOON
    }
  }
}

/** Il nome dell'attivita', con le parole del Laboratorio. */
internal fun ToolContext.activityName(activity: OutdoorActivity): String = string(
  when (activity) {
    OutdoorActivity.RUN -> R.string.lab_activity_run
    OutdoorActivity.BIKE -> R.string.lab_activity_bike
    OutdoorActivity.LAUNDRY -> R.string.lab_activity_laundry
    OutdoorActivity.GOLDEN_HOUR -> R.string.lab_activity_golden_hour
    OutdoorActivity.STARS -> R.string.lab_activity_stars
  },
)

/** La ragione in parole, come nel Laboratorio: «pioggia», «vento», «cielo che non diventa mai buio». */
internal fun ToolContext.limitText(limit: WindowLimit): String = string(
  when (limit) {
    WindowLimit.STORM -> R.string.lab_limit_storm
    WindowLimit.RAIN -> R.string.lab_limit_rain
    WindowLimit.WIND -> R.string.lab_limit_wind
    WindowLimit.HEAT -> R.string.lab_limit_heat
    WindowLimit.COLD -> R.string.lab_limit_cold
    WindowLimit.UV -> R.string.lab_limit_uv
    WindowLimit.HUMIDITY -> R.string.lab_limit_humidity
    WindowLimit.NIGHT -> R.string.lab_limit_night
    WindowLimit.CLOUDS -> R.string.lab_limit_clouds
    WindowLimit.MOONLIGHT -> R.string.lab_limit_moonlight
    WindowLimit.BRIGHT_NIGHT -> R.string.lab_limit_bright_night
    WindowLimit.NO_DATA -> R.string.lab_limit_no_data
  },
)

/** Un fatto della finestra in parole, nelle unita' dell'utente (le stesse frasi delle schede del Laboratorio). */
internal fun ToolContext.factText(fact: WindowFact): String = when (fact) {
  WindowFact.Dry -> string(R.string.lab_fact_dry)
  is WindowFact.RainChance -> string(R.string.lab_fact_rain_chance, units.percent(fact.percent / 100.0))
  is WindowFact.Wind -> when (fact.level) {
    WindLevel.CALM -> string(R.string.lab_fact_wind_calm)
    WindLevel.MODERATE -> string(R.string.lab_fact_wind_moderate, units.wind(fact.kmh))
    WindLevel.STRONG -> string(R.string.lab_fact_wind_strong, units.wind(fact.kmh))
  }
  is WindowFact.Gusts -> string(R.string.lab_fact_gusts, units.wind(fact.kmh))
  is WindowFact.FeelsLike -> string(R.string.lab_fact_feels_like, units.degrees(fact.celsius))
  is WindowFact.Temperature -> string(R.string.lab_fact_air_temperature, units.degrees(fact.celsius))
  is WindowFact.HighUv -> string(R.string.lab_fact_high_uv, units.num(fact.index, 0))
  is WindowFact.Humidity -> string(if (fact.dry) R.string.lab_fact_dry_air else R.string.lab_fact_humid_air, units.percent(fact.percent / 100.0))
  is WindowFact.Clouds -> when (fact.level) {
    CloudLevel.CLEAR -> string(R.string.lab_fact_clear_sky)
    CloudLevel.SOME -> string(R.string.lab_fact_some_clouds, units.percent(fact.percent / 100.0))
    CloudLevel.OVERCAST -> string(R.string.lab_fact_overcast)
  }
  is WindowFact.Darkness -> string(if (fact.full) R.string.lab_fact_full_dark else R.string.lab_fact_partial_dark)
  is WindowFact.Moon -> if (fact.up) string(R.string.lab_fact_moon_up, units.percent(fact.illuminationPercent / 100.0)) else string(R.string.lab_fact_moon_down)
}

/** «asciutto, vento debole, percepiti 14°». */
internal fun ToolContext.factsText(facts: List<WindowFact>): String = facts.joinToString(string(R.string.lab_fact_separator)) { factText(it) }

/**
 * La nota della scheda (al piu' 160 caratteri): i fatti nell'ordine in cui si dicono e, per una finestra solo discreta,
 * «Non ideale: …». Si tolgono fatti interi dalla coda finche' la nota ci sta, invece di tagliare a meta' parola.
 */
internal fun ToolContext.windowNote(window: ActivityWindow): String? {
  val reason = window.limit?.takeIf { window.quality == WindowQuality.FAIR }?.let { string(R.string.lab_window_fair_reason, limitText(it)) }
  val separator = string(R.string.lab_fact_separator)
  val facts = window.facts.map { factText(it) }.toMutableList()
  while (true) {
    val note = (facts + listOfNotNull(reason)).joinToString(separator)
    if (note.length <= NOTE_MAX_CHARS || facts.isEmpty()) return note.takeIf { it.isNotBlank() && it.length <= NOTE_MAX_CHARS }
    facts.removeAt(facts.lastIndex)
  }
}

private const val NOTE_MAX_CHARS = 160

/**
 * Ondata 2c-4b · R36 FW-06 · `meteo_viaggio`: il meteo lungo un viaggio. Da 2 a 12 tappe nell'ordine del percorso, ognuna
 * con il luogo (o `lat`/`lon`) e l'ora di passaggio; per ogni tappa la condizione, la temperatura e la pioggia dell'ora
 * fusa piu' vicina (entro un'ora) nelle previsioni di quel posto. Solo dati che l'app sa produrre: le ore fuse per le
 * coordinate delle tappe, senza interpolare fra posti o fra ore.
 *
 * **Il budget di rete** e' quello di `meteo_agenda`: al piu' [MAX_PLACES] luoghi diversi cercati e scaricati per chiamata
 * (lo stesso posto due volte conta una volta), [FETCH_CONCURRENCY] alla volta e dentro una scadenza interna
 * ([FETCH_DEADLINE_MILLIS]) sotto il tetto di 30 s dell'orchestratore. Ogni tappa dice il suo luogo: una tappa senza
 * luogo non diventa il posto selezionato («qui» si', perche' esplicito). Le tappe senza luogo, oltre il budget, arrivate
 * tardi, oltre l'orizzonte o senza una condizione nota restano **senza dati**, e il testo dice quali e perche'.
 *
 * **La scheda** `weather/trip` mostra le tappe con i dati dalla partenza fino al primo buco (almeno due): una scheda con
 * una tappa tolta in mezzo direbbe un viaggio che non e' quello. Se il viaggio si ferma prima della fine il titolo lo
 * dice («… · dati fino a Barberino»). Le coordinate di una tappa senza nome arrivano arrotondate a due decimali, come in
 * tutti gli strumenti.
 */
class TripWeatherTool(
  private val resolver: WeatherPlaceResolver,
  private val fetchDeadlineMillis: Long = FETCH_DEADLINE_MILLIS,
) : WeatherTool() {
  override val name = "meteo_viaggio"
  override val group = ToolGroup.HOURLY
  override val description = "Il meteo lungo un viaggio: da 2 a 12 tappe nell'ordine del percorso, ognuna con luogo (o lat/lon) e ora di passaggio ISO-8601. " +
    "Per ogni tappa condizione, temperatura e pioggia previste a quell'ora; dice quali tappe restano senza dati. Al piu' $MAX_PLACES luoghi diversi per chiamata."
  override val parameters = Schema.obj(
    mapOf(
      "tappe" to buildJsonObject {
        put("type", "array")
        put("description", "le tappe nell'ordine del viaggio (da 2 a $MAX_LEGS), ognuna con luogo e ora_iso (ISO-8601), e lat/lon se noti")
        put(
          "items",
          Schema.obj(
            mapOf(
              // Obbligatorio: una tappa senza luogo non diventa il posto selezionato. «qui» resta ammesso, perche' esplicito.
              "luogo" to Schema.str("il posto della tappa (obbligatorio; \"qui\" per la posizione selezionata; con lat/lon fa da nome)"),
              "lat" to Schema.latitude,
              "lon" to Schema.longitude,
              "ora_iso" to Schema.str("ora di passaggio ISO-8601 (es. 2026-12-10T08:40+01:00 o 2026-12-10T08:40)"),
            ),
            required = listOf("luogo", "ora_iso"),
          ),
        )
      },
      "titolo" to Schema.str("nome breve del viaggio, opzionale"),
    ),
    required = listOf("tappe"),
  )

  /** Una tappa letta: con i dati ([Ok]) o senza, col perche' ([Missing]). */
  private sealed interface Leg {
    val index: Int
    val label: String?

    class Ok(
      override val index: Int,
      val place: ResolvedPlace,
      val snapshot: WeatherSnapshot,
      val ctx: ToolContext,
      val timeMillis: Long,
      val hour: FusedHour,
    ) : Leg {
      override val label: String get() = place.label
    }

    class Missing(override val index: Int, override val label: String?, val reason: String) : Leg
  }

  /** Un luogo cercato e scaricato: trovato o no, con o senza istantanea, o caduto per un errore dei servizi. */
  private class Fetched(val place: ResolvedPlace?, val snapshot: WeatherSnapshot?, val failed: Boolean = false)

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    val all = (args["tappe"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
    if (all.size < 2) return ToolOutput.error("servono almeno due tappe, nell'ordine del viaggio")
    val raw = all.take(MAX_LEGS)
    val dropped = all.size - raw.size
    // 1. La chiave del luogo di ogni tappa valida (con un luogo e un'ora che si capisce), e le prime MAX_PLACES distinte:
    //    il budget di rete. Lo stesso posto due volte si cerca e si scarica una volta sola.
    val keys = raw.map { leg -> leg.takeIf { hasPlace(it) && validTime(it, ctx) }?.let(AgendaWeatherTool::placeCacheKey) }
    val budget = keys.filterNotNull().distinct().take(MAX_PLACES)
    val firstLeg = budget.associateWith { key -> raw[keys.indexOf(key)] }
    // 2. I luoghi, tre alla volta e dentro la scadenza: quello che arriva in tempo resta, il resto si dice.
    val fetched = fetchPlaces(firstLeg, ctx)
    val legs = raw.mapIndexed { i, leg -> read(i + 1, leg, keys[i], budget, fetched, ctx) }
    val ok = legs.filterIsInstance<Leg.Ok>()

    val lines = mutableListOf<String>()
    lines += "Campioni del MODELLO (non misure), all'ora fusa piu' vicina al passaggio in ogni tappa; le tappe senza dati restano sconosciute."
    legs.forEach { leg -> lines += line(leg) }
    if (dropped > 0) lines += "Nota: considerate le prime $MAX_LEGS tappe su ${all.size} ($dropped ignorate)."
    val text = ToolText.limit(lines.joinToString("\n"))

    val oldest = ok.minOfOrNull { it.snapshot.fetchedAtMillis }
    val anyStale = ok.any { DataAge.of(it.snapshot.fetchedAtMillis, it.ctx.nowMillis) != DataFreshness.FRESH }
    val freshness = oldest?.let { ToolFreshness(observedAtMillis = it, stale = anyStale) }
    if (ok.isEmpty()) {
      return ToolOutput(
        text = text,
        result = ToolResultDetails(
          outcome = ToolOutcome.ERROR,
          error = ToolError("no_data", "nessuna tappa con una previsione", retryable = true),
        ),
      )
    }
    val prefix = legs.takeWhile { it is Leg.Ok }.map { it as Leg.Ok }
    val card = if (anyStale || prefix.size < 2) null else tripCard(args, legs, prefix, dropped, ctx)
    return ToolOutput(
      text = text,
      result = ToolResultDetails(
        outcome = if (ok.size == legs.size && dropped == 0) ToolOutcome.COMPLETED else ToolOutcome.PARTIAL,
        freshness = freshness,
        card = card,
      ),
    )
  }

  /**
   * Una tappa ha un luogo se lo dice: un nome (anche «qui») o **entrambe** le coordinate con un valore. Conta il valore,
   * non la chiave: i modelli scrivono spesso `"lat": null` sui campi facoltativi, e una tappa cosi' finirebbe sul posto
   * selezionato. Senza luogo, non si prende il posto selezionato.
   */
  private fun hasPlace(leg: JsonObject): Boolean =
    leg.str("luogo") != null || (leg.double("lat") != null && leg.double("lon") != null)

  private fun validTime(leg: JsonObject, ctx: ToolContext): Boolean =
    leg.str("ora_iso")?.let { AgendaWeatherTool.parseIsoMillis(it, ctx.zone) } != null

  /**
   * Cerca e scarica i luoghi con al piu' [FETCH_CONCURRENCY] richieste insieme e una scadenza interna di
   * [fetchDeadlineMillis], sotto il tetto di 30 s dell'orchestratore di PampAI: allo scadere si tiene quello che e'
   * arrivato, e le tappe rimaste diventano «senza dati (tempo scaduto)» invece di perdere tutto il viaggio.
   */
  private suspend fun fetchPlaces(legs: Map<String, JsonObject>, ctx: ToolContext): Map<String, Fetched> {
    val done = ConcurrentHashMap<String, Fetched>()
    val gate = Semaphore(FETCH_CONCURRENCY)
    withTimeoutOrNull(fetchDeadlineMillis) {
      coroutineScope {
        legs.forEach { (key, leg) ->
          launch {
            gate.withPermit {
              done[key] = try {
                val place = resolver.resolveFromArgs(leg, ctx.selected)
                Fetched(place, place?.let { resolver.snapshot(it) })
              } catch (cancelled: CancellationException) {
                throw cancelled
              } catch (_: Exception) {
                Fetched(null, null, failed = true)
              }
            }
          }
        }
      }
    }
    return done
  }

  private fun read(
    index: Int,
    leg: JsonObject,
    key: String?,
    budget: List<String>,
    fetched: Map<String, Fetched>,
    ctx: ToolContext,
  ): Leg {
    val rawTime = leg.str("ora_iso") ?: return Leg.Missing(index, null, "ora di passaggio mancante")
    if (AgendaWeatherTool.parseIsoMillis(rawTime, ctx.zone) == null) return Leg.Missing(index, null, "ora di passaggio non riconosciuta")
    key ?: return Leg.Missing(index, null, "luogo mancante")
    if (key !in budget) return Leg.Missing(index, null, "oltre il limite di $MAX_PLACES luoghi diversi per chiamata")
    val entry = fetched[key] ?: return Leg.Missing(index, null, "tempo scaduto, i servizi meteo non hanno risposto in tempo")
    if (entry.failed) return Leg.Missing(index, null, "servizi meteo non raggiungibili")
    val place = entry.place ?: return Leg.Missing(index, null, "luogo non trovato")
    val snapshot = entry.snapshot ?: return Leg.Missing(index, place.label, "nessun dato dai servizi meteo")
    val local = ctx.atPlace(place, snapshot)
    // Un'ora senza fuso vale nel fuso della tappa.
    val at = AgendaWeatherTool.parseIsoMillis(rawTime, local.zone)
      ?: return Leg.Missing(index, place.label, "ora di passaggio non riconosciuta")
    val nearest = snapshot.fused.hours.minByOrNull { abs(it.timestampMillis - at) }?.takeIf { abs(it.timestampMillis - at) <= HOUR_MILLIS }
      ?: return Leg.Missing(index, place.label, "nessuna previsione a quell'ora (fuori dall'orizzonte dei servizi)")
    val hour = nearest.withRainOf(snapshot.hoursAt(local.nowMillis).hourContaining(at))
    if (WeatherToolCards.conditionCode(hour.kind) == null) return Leg.Missing(index, place.label, "condizione non nota a quell'ora")
    return Leg.Ok(index, place, snapshot, local, at, hour)
  }

  private fun line(leg: Leg): String = when (leg) {
    is Leg.Missing -> "- tappa ${leg.index}" + (leg.label?.let { " · $it" } ?: "") + ": senza dati (${leg.reason})"
    is Leg.Ok -> {
      val u = leg.ctx.units
      val parts = mutableListOf(leg.ctx.kindLabel(leg.hour.kind))
      leg.hour.value(FusionVariables.TEMPERATURE)?.takeIf(Double::isFinite)?.let { parts += u.temperature(it) }
      leg.hour.value(FusionVariables.PRECIP_PROBABILITY)?.takeIf(Double::isFinite)?.let { parts += "pioggia ${it.roundToInt()}%" }
      leg.hour.value(FusionVariables.PRECIPITATION)?.takeIf { it.isFinite() && it >= 0.05 }?.let { parts += u.precipitation(it) }
      leg.hour.value(FusionVariables.WIND_SPEED)?.takeIf(Double::isFinite)?.let { parts += "vento ${u.wind(it)}" }
      "- tappa ${leg.index} · ${leg.label} · ${leg.ctx.dayTimeLabel(leg.timeMillis)} (ora del modello ${leg.ctx.timeLabel(leg.hour.timestampMillis)}): " +
        parts.joinToString(" · ")
    }
  }

  /**
   * La scheda: le tappe dalla partenza fino al primo buco. Il titolo e' quello dato, o «Partenza → Arrivo» solo se l'arrivo
   * vero si conosce (l'ultima tappa del viaggio, con il suo posto): altrimenti «Da Partenza», perche' una tappa di mezzo
   * non diventi l'arrivo. Se la scheda si ferma prima della fine, «· dati fino a …» resta intero: si accorcia la base.
   */
  private fun tripCard(args: JsonObject, legs: List<Leg>, prefix: List<Leg.Ok>, dropped: Int, ctx: ToolContext): ToolCard? {
    val first = prefix.first()
    val arrival = legs.last().label?.takeIf { dropped == 0 }
    val base = AgendaWeatherTool.sanitizeInlineText(args.str("titolo"), TITLE_MAX)
      ?: if (arrival != null) ctx.string(R.string.aria_card_trip_title, first.label, arrival) else ctx.string(R.string.aria_card_trip_from, first.label)
    val title = if (prefix.size < legs.size) partialTitle(base, prefix.last().label, ctx) else base
    return WeatherToolCards.weatherTrip(
      legs = prefix.map { leg ->
        TripLeg(
          place = leg.label,
          timeMillis = leg.timeMillis,
          zone = leg.ctx.zone,
          kind = leg.hour.kind,
          condition = leg.ctx.kindLabel(leg.hour.kind),
          temperatureC = leg.hour.value(FusionVariables.TEMPERATURE),
          rainProbabilityPercent = leg.hour.value(FusionVariables.PRECIP_PROBABILITY),
        )
      },
      title = title,
      date = Instant.ofEpochMilli(first.timeMillis).atZone(first.ctx.zone).toLocalDate(),
      open = WeatherCardLinks.open(WeatherCardPage.HOURLY, first.place),
    )
  }

  /** «Base · dati fino a X» entro i 120 caratteri del titolo: se non ci sta, si accorcia la base e il suffisso resta intero. */
  private fun partialTitle(base: String, last: String, ctx: ToolContext): String {
    val full = ctx.string(R.string.aria_card_trip_partial, base, last)
    val over = full.length - TITLE_MAX
    if (over <= 0) return full
    var end = (base.length - over).coerceAtLeast(0)
    if (end > 0 && base[end - 1].isHighSurrogate()) end--
    return ctx.string(R.string.aria_card_trip_partial, base.substring(0, end).trimEnd(), last)
  }

  companion object {
    /** Le tappe di `weather/trip`: al piu' 12. */
    const val MAX_LEGS: Int = 12

    /** Il budget di rete di Aria per chiamata: gli stessi luoghi di `meteo_agenda`. */
    const val MAX_PLACES: Int = AgendaWeatherTool.MAX_EVENTS

    /** Quanti luoghi si cercano e si scaricano insieme. */
    const val FETCH_CONCURRENCY: Int = 3

    /** La scadenza interna dei luoghi del viaggio: sotto i 30 s che l'orchestratore di PampAI da' a uno strumento. */
    const val FETCH_DEADLINE_MILLIS: Long = 20_000L

    private const val HOUR_MILLIS: Long = 3_600_000L
    private const val TITLE_MAX: Int = 120
  }
}
