package dev.pampa.fluidweather.core.ai.tools

import dev.antigravity.fluidengine.ai.tools.Schema
import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.ai.tools.ToolResultDetails
import dev.antigravity.fluidengine.ai.tools.ToolText
import dev.pampa.fluidweather.core.ai.data.PlaceResolver
import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.ai.data.WeatherPlaceResolver
import dev.pampa.fluidweather.core.ai.grounding.SharedWeatherFactsOutcome
import dev.pampa.fluidweather.core.ai.grounding.sharedWeatherFactsOutcome
import dev.pampa.fluidweather.core.weather.radar.DbzPalette
import dev.pampa.fluidweather.core.weather.radar.RadarSample
import dev.pampa.fluidweather.core.weather.radar.RadarTrend
import dev.antigravity.fluidengine.ai.tools.Args.int
import dev.antigravity.fluidengine.ai.tools.Args.str
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.antigravity.fluidengine.ai.tools.ToolCard
import dev.pampa.fluidweather.core.model.GeoPoint
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.WeatherBrief
import dev.pampa.fluidweather.core.ai.data.AiDataSources
import dev.pampa.fluidweather.core.weather.NowcastSnapshot
import dev.pampa.fluidweather.core.weather.radar.RadarReading
import dev.pampa.fluidweather.nowcast.verdict.NowcastVerdict
import dev.pampa.fluidweather.core.weather.NextHoursOutlook
import dev.pampa.fluidweather.core.weather.NextHoursRainPolicy
import dev.pampa.fluidweather.core.weather.NextHoursState
import dev.pampa.fluidweather.core.weather.NextHoursTimeline
import dev.pampa.fluidweather.core.weather.NextHoursTimelineModel
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.strings.R
import dev.pampa.fluidweather.strings.compassPoint
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.CancellationException

/**
 * Pioggia e neve nelle prossime ore: probabilita', accumuli, inizio e fine, tipo.
 *
 * Ondata 2c-4b · R36 FW-06 · Per la prossima ora (fino a [NOWCAST_CARD_MAX_HOURS] ore chieste) la scheda e'
 * `weather/nowcast`: le intensita' a passi di 5 minuti della timeline «prossime 2 ore» (2c-1, [NextHoursTimelineModel]),
 * la stessa della Home e dei widget, con il radar **solo dalla cache** e il barometro solo dove e' il telefono. Per un
 * orizzonte piu' lungo, o senza timeline, resta la scheda ora per ora (`weather/hours`). Tutte e due aprono la pagina
 * «Precipitazioni» del posto (R36 FW-05).
 */
class UpcomingPrecipitationTool internal constructor(
  private val resolver: WeatherPlaceResolver,
  /** La timeline «prossime 2 ore» del posto, solo da dati gia' in cache; null se non c'e' o se il brief la contraddice. */
  private val nextHours: suspend (ResolvedPlace, WeatherSnapshot?, ToolContext) -> NextHoursTimeline? = { _, _, _ -> null },
  private val sharedFacts: suspend (ResolvedPlace, ToolContext) -> SharedWeatherFactsOutcome,
) : WeatherTool() {
  constructor(resolver: WeatherPlaceResolver) : this(
    resolver = resolver,
    nextHours = { place, snapshot, ctx -> nextHoursFromCache(place, snapshot, ctx.clock(), NextHoursCache.of(ctx.sources)) },
    sharedFacts = { place, ctx -> sharedWeatherFactsOutcome(place, resolver, ctx) },
  )

  override val name = "pioggia_prossime_ore"
  override val group = ToolGroup.PRECIP
  override val description = "Precipitazioni previste ora per ora nelle prossime N ore (max 48): probabilita', quantita', tipo (pioggia/neve/temporale), valutazione condivisa di pioggia e transizioni; dettagli del modello distinti. Per le prossime 2 ore anche i passi da 5 minuti (radar in cache, barometro, modelli)."
  override val parameters = Schema.obj(Schema.placeParams("ore" to Schema.int("quante ore avanti (1-48)", 1, 48)))

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    val place = resolver.resolveFromArgs(args, ctx.selected)
      ?: return ToolOutput.error(ToolPhrases.PLACE_NOT_FOUND.removePrefix("errore:").trim())
    val facts = sharedFacts(place, ctx)
    if (facts.invalidated) {
      return ToolOutput(
        text = facts.text,
        result = ToolResultDetails(outcome = ToolOutcome.UNCERTAIN),
      )
    }
    val hoursAhead = (args.int("ore") ?: 12).coerceIn(1, 48)
    val detailOut = HourlyForecastTool(resolver).run(
      kotlinx.serialization.json.buildJsonObject {
        put("luogo", kotlinx.serialization.json.JsonPrimitive(""))
        put("a_ore", kotlinx.serialization.json.JsonPrimitive(hoursAhead))
      },
      ToolContext({ ctx.sources }, { ctx.units }, { ctx.resources }, ctx.locale, ctx.zone, ctx.nowMillis, place, ctx.actionsEnabled, ctx.actions, ctx.clock),
    )
    val detailOk = detailOut.result?.outcome == ToolOutcome.COMPLETED

    // R36 · FW-06: la prossima ora minuto per minuto, dalla stessa timeline della Home. L'istantanea si rilegge **solo dalla
    // cache** (quella appena scaricata per le ore, fino a 12 ore): mai un secondo giro di rete dentro il tetto di 30 s
    // dello strumento. Le ore troppo vecchie le scarta la timeline.
    val snapshot = resolver.cachedSnapshot(place, PlaceResolver.STALE_MAX_AGE_MILLIS)
    val local = snapshot?.let { ctx.atPlace(place, it) } ?: ctx
    val timeline = if (hoursAhead > NOWCAST_CARD_MAX_HOURS) null else try {
      nextHours(place, snapshot, local)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    }
    val open = WeatherCardLinks.open(WeatherCardPage.PRECIPITATION, place)
    val stale = detailOut.result?.freshness?.stale == true
    val nowcastCard = timeline?.takeIf { !stale && hoursAhead <= NOWCAST_CARD_MAX_HOURS }?.let { nowcastCard(place, it, local, open) }
    val hoursCard = detailOut.result?.card?.copy(open = open)?.validated()
    val combinedResult = if (detailOk) {
      detailOut.result!!.copy(card = nowcastCard ?: hoursCard)
    } else {
      ToolResultDetails(
        outcome = ToolOutcome.PARTIAL,
        freshness = detailOut.result?.freshness,
        card = nowcastCard,
      )
    }
    // I passi da 5 minuti (circa 26 righe) servono al modello solo per la prossima ora, come la scheda.
    val nowcastText = timeline?.takeIf { hoursAhead <= NOWCAST_CARD_MAX_HOURS }?.let { "\n\n${local.nextHoursText(it)}" }.orEmpty()
    return ToolOutput(
      text = "${facts.text}$nowcastText\n\nMODEL forecast samples (not measurements or onset/end times; gaps remain unknown):\n${detailOut.text}",
      result = combinedResult,
    )
  }

  /**
   * La scheda dei passi da 5 minuti. Il riassunto e' quello della Home, ma solo se la scheda porta tutti i passi della
   * timeline: se un buco la accorcia, il riassunto parlerebbe di minuti che la scheda non ha, e si omette.
   */
  private fun nowcastCard(place: ResolvedPlace, timeline: NextHoursTimeline, ctx: ToolContext, open: String?): ToolCard? {
    val rates = timeline.steps.map { it.rateMmPerHour }
    val complete = rates.all { it != null && it.isFinite() && it in 0.0..500.0 }
    return WeatherToolCards.weatherNowcast(
      place = place.label,
      fromMillis = timeline.steps.first().timestampMillis,
      stepMinutes = NextHoursTimelineModel.STEP_MINUTES,
      rainMmH = rates,
      zone = ctx.zone,
      summary = if (complete) ctx.nextHoursSummary(timeline) else null,
      open = open,
    )
  }

  companion object {
    val WET_KINDS = setOf(WeatherKind.DRIZZLE, WeatherKind.RAIN, WeatherKind.HEAVY_RAIN, WeatherKind.SLEET, WeatherKind.SNOW, WeatherKind.HEAVY_SNOW, WeatherKind.THUNDERSTORM)

    /** Fino a quante ore chieste la scheda e' quella minuto per minuto: le tre ore di `weather/nowcast`. */
    const val NOWCAST_CARD_MAX_HOURS: Int = 3
  }
}

/**
 * Ondata 2c-4b · Le letture della timeline «prossime 2 ore», **tutte senza rete**: il brief in cache, il radar in cache
 * ([dev.pampa.fluidweather.core.weather.WeatherBriefService.cachedRadarSample]: e' l'unico accesso al radar che la
 * timeline ha) e il verdetto del barometro. Un'interfaccia sola cosi' la scelta degli ingressi si prova da sola.
 */
internal interface NextHoursCache {
  suspend fun brief(place: Place, point: GeoPoint, snapshot: WeatherSnapshot): WeatherBrief?
  suspend fun radar(point: GeoPoint): RadarSample?
  fun barometerAvailable(): Boolean
  suspend fun nowcast(snapshot: WeatherSnapshot, nowMillis: Long, latitude: Double, longitude: Double): NowcastSnapshot?

  companion object {
    fun of(sources: AiDataSources): NextHoursCache = object : NextHoursCache {
      override suspend fun brief(place: Place, point: GeoPoint, snapshot: WeatherSnapshot): WeatherBrief =
        sources.weatherBriefService.cachedBrief(place, point, snapshot)

      override suspend fun radar(point: GeoPoint): RadarSample? = sources.weatherBriefService.cachedRadarSample(point)

      override fun barometerAvailable(): Boolean = sources.barometerAvailable()

      override suspend fun nowcast(snapshot: WeatherSnapshot, nowMillis: Long, latitude: Double, longitude: Double): NowcastSnapshot? =
        sources.nowcast.evaluate(
          snapshot = snapshot,
          nowMillis = nowMillis,
          calibrationProgress = sources.calibrationController.progress.value?.let { it.completedSeconds to it.totalSeconds },
          record = false,
          pointLatitude = latitude,
          pointLongitude = longitude,
        )
    }
  }
}

/** Gli ingressi della fusione breve: il radar in cache e, solo dove e' il telefono, il verdetto del barometro. */
internal data class NextHoursInputs(
  val radar: RadarReading?,
  val verdict: NowcastVerdict?,
  val barometerHistoryHours: Double,
)

/**
 * Gli ingressi per [place]: il radar sempre e solo dalla cache, al punto del posto; il barometro solo per la posizione del
 * telefono e solo se il telefono ne ha uno (per un altro posto il sensore non c'e', come nella Home).
 */
internal suspend fun nextHoursInputs(place: ResolvedPlace, snapshot: WeatherSnapshot, nowMillis: Long, cache: NextHoursCache): NextHoursInputs {
  val radar = (cache.radar(GeoPoint(place.latitude, place.longitude)) as? RadarSample.Ok)?.reading
  val nowcast = if (place.isGps && cache.barometerAvailable()) {
    cache.nowcast(snapshot, nowMillis, place.latitude, place.longitude)
  } else {
    null
  }
  return NextHoursInputs(radar, nowcast?.verdict, nowcast?.historyHours ?: 0.0)
}

/**
 * Ondata 2c-4b · La timeline «prossime 2 ore» del posto, **senza rete**: le ore fuse dell'istantanea (con la soglia di
 * freschezza delle decisioni) e gli ingressi di [nextHoursInputs]. Si mostra solo se il brief in cache non la contraddice
 * nella prima ora ([NextHoursRainPolicy.shown]): la stessa porta della Home e dei widget. Senza istantanea, niente.
 */
internal suspend fun nextHoursFromCache(place: ResolvedPlace, snapshot: WeatherSnapshot?, nowMillis: Long, cache: NextHoursCache): NextHoursTimeline? {
  snapshot ?: return null
  val domain = Place(
    place.placeId ?: PlaceResolver.adHocId(place.latitude, place.longitude),
    place.name,
    place.region,
    place.latitude,
    place.longitude,
    place.zoneId,
  )
  val brief = cache.brief(domain, GeoPoint(place.latitude, place.longitude), snapshot)
  val inputs = nextHoursInputs(place, snapshot, nowMillis, cache)
  val timeline = NextHoursTimelineModel.build(
    nowMillis = nowMillis,
    fusedHours = snapshot.fused.hours,
    dataAtMillis = snapshot.fetchedAtMillis,
    radar = inputs.radar,
    verdict = inputs.verdict,
    barometerHistoryHours = inputs.barometerHistoryHours,
  )
  return NextHoursRainPolicy.shown(NextHoursRainPolicy.forecast(brief, nowMillis), timeline)
}

/** Il riassunto della timeline, con le stesse frasi della Home (`next_hours_*`), negli orari del posto. */
internal fun ToolContext.nextHoursSummary(timeline: NextHoursTimeline): String {
  val steps = timeline.steps
  fun time(index: Int): String = timeLabel(steps[index].timestampMillis)
  return when (timeline.outlook) {
    NextHoursOutlook.ALL_DRY ->
      if (timeline.coversFullHorizon) string(R.string.next_hours_all_dry) else string(R.string.next_hours_dry_until, time(steps.lastIndex))
    NextHoursOutlook.ALL_WET ->
      if (timeline.coversFullHorizon) string(R.string.next_hours_all_wet) else string(R.string.next_hours_wet_until, time(steps.lastIndex))
    NextHoursOutlook.UNCERTAIN -> string(R.string.next_hours_uncertain)
    NextHoursOutlook.RAIN_NOW -> string(R.string.next_hours_rain_now)
    NextHoursOutlook.RAIN_LATER -> string(R.string.next_hours_rain_later, time(timeline.firstWetIndex ?: 0))
    NextHoursOutlook.DRY_WINDOW -> timeline.dryWindow
      ?.let { string(R.string.next_hours_dry_window_a11y, timeLabel(it.startMillis), timeLabel(it.endMillis)) }
      ?: string(R.string.next_hours_uncertain)
  }
}

/** I passi da 5 minuti per il modello: ora, stato, probabilita', intensita' quando c'e', e se il radar ha pesato. */
internal fun ToolContext.nextHoursText(timeline: NextHoursTimeline): String = ToolText.build {
  line(
    "prossime 2 ore a passi di ${NextHoursTimelineModel.STEP_MINUTES} min (fusione di radar in cache, barometro solo dove e' il telefono, modelli: stima, non misura)",
    nextHoursSummary(timeline),
  )
  timeline.steps.forEach { step ->
    val state = when (step.state) {
      NextHoursState.DRY -> "asciutto"
      NextHoursState.UNCERTAIN -> "pioggia possibile"
      NextHoursState.WET -> "pioggia probabile"
    }
    val rate = step.rateMmPerHour?.takeIf { it >= 0.05 }?.let { " · ${units.precipitation(it)}/h" } ?: ""
    val radar = if (step.radar) " · radar" else ""
    line("${timeLabel(step.timestampMillis)} · $state · ${step.probabilityPercent.roundToInt()}%$rate$radar")
  }
}

/** Il radar letto come numeri attorno al posto. */
class RadarAroundTool internal constructor(
  private val resolvePlace: suspend (String?, ResolvedPlace?) -> ResolvedPlace?,
  private val sampleRadar: suspend (Double, Double, ToolContext) -> RadarSample,
  private val clock: () -> Long,
  private val shared: (suspend (ResolvedPlace, ToolContext) -> String)? = null,
  private val resolveArgs: (suspend (JsonObject, ResolvedPlace?) -> ResolvedPlace?)? = null,
  private val contextAt: suspend (ResolvedPlace, ToolContext) -> ToolContext = { place, ctx -> ctx.atPlace(place, null) },
) : WeatherTool() {
  constructor(resolver: PlaceResolver, clock: () -> Long = System::currentTimeMillis) : this(
    { query, selected -> resolver.resolve(query, selected) },
    { latitude, longitude, ctx -> ctx.sources.radarSampler.sample(latitude, longitude) },
    clock,
    { place, ctx -> dev.pampa.fluidweather.core.ai.grounding.sharedWeatherFacts(place, resolver, ctx) },
    { args, selected -> resolver.resolveFromArgs(args, selected) },
    { place, ctx -> resolver.contextAt(place, ctx) },
  )
  override val name = "radar_intorno"
  override val group = ToolGroup.PRECIP
  override val description = "Il radar RainViewer attorno al posto: intensita' sul punto, eco piu' vicino (distanza e direzione), copertura nei 30 km, tendenza dell'ultima ora, moto delle celle; pioggia e transizioni solo dalla valutazione condivisa. E' una stima da immagini."
  override val parameters = Schema.obj(Schema.placeParams())

  override suspend fun answer(args: JsonObject, ctx: ToolContext): String {
    val place = (if (resolveArgs != null) resolveArgs.invoke(args, ctx.selected) else resolvePlace(args.str("luogo"), ctx.selected))
      ?: return ToolPhrases.PLACE_NOT_FOUND
    val sharedFacts = shared?.invoke(place, ctx)
    val sample = sampleRadar(place.latitude, place.longitude, ctx)
    // The chat context predates orchestration and IO. Recheck at actual consumption.
    val consumedAtMillis = clock()
    val reading = when (sample) {
      is RadarSample.Unavailable -> return listOfNotNull(sharedFacts, "radar non disponibile").joinToString("\n")
      is RadarSample.Ok -> sample.reading
    }
    if (!reading.isUsableAt(consumedAtMillis)) return listOfNotNull(sharedFacts, "radar non disponibile: fotogramma vecchio, copertura sconosciuta o raster incompleto").joinToString("\n")
    val eta = reading.absoluteEta(consumedAtMillis)
    if (eta?.transitionAlreadyPassed == true) return listOfNotNull(sharedFacts, "radar: transizione stimata gia' trascorsa; serve un nuovo fotogramma. Fonte RainViewer, stima da immagini; il fotogramma precedente non basta a stabilire la pioggia attuale.").joinToString("\n")
    val u = ctx.units
    val local = contextAt(place, ctx)
    fun label(dbz: Int): String = when (DbzPalette.intensity(dbz)) {
      DbzPalette.Intensity.NONE -> "nulla"
      DbzPalette.Intensity.DRIZZLE -> "pioviggine"
      DbzPalette.Intensity.LIGHT -> "leggera"
      DbzPalette.Intensity.MODERATE -> "moderata"
      DbzPalette.Intensity.HEAVY -> "forte"
      DbzPalette.Intensity.VERY_HEAVY -> "molto forte"
      DbzPalette.Intensity.HAIL -> "violenta/grandine"
    }
    return ToolText.build {
      sharedFacts?.let { line(it) }
      line("luogo", place.label)
      val frameAgeMin = ((consumedAtMillis - reading.frameTimeMillis) / 60_000.0).roundToInt().coerceAtLeast(0)
      line("fotogramma", "${local.timeLabel(reading.frameTimeMillis)} (${local.zone.id}, $frameAgeMin min fa), riquadro ${reading.boxKm} km, fonte RainViewer")
      line("sul punto", "${label(reading.atPointDbz)} (${reading.atPointDbz} dBZ" + (if (reading.atPointDbz >= 10) ", ~${u.precipitation(DbzPalette.rateMmPerHour(reading.atPointDbz))}/h" else "") + ")")
      reading.nearest?.let {
        line("eco piu' vicino", "${u.distance(it.km, 1)} verso ${compassPoint(ctx.resources, it.bearingDeg.toDouble())} (${it.bearingDeg}°), ${label(it.maxDbz)} ${it.maxDbz} dBZ")
      } ?: line("eco piu' vicino", "nessuno entro ${u.distance(reading.searchedKm)}")
      line("copertura nei ${reading.boxKm} km", "${reading.areaRainingPct}% dell'area con eco, massimo ${reading.maxDbz} dBZ (${label(reading.maxDbz)})")
      line(
        "tendenza ultima ora",
        when (reading.trend) {
          RadarTrend.INTENSIFYING -> "in intensificazione"
          RadarTrend.WEAKENING -> "in attenuazione"
          RadarTrend.STEADY -> "stabile"
          RadarTrend.NO_ECHO -> "nessun eco nei fotogrammi completi disponibili"
        },
      )
      reading.motion?.let { m ->
        if (m.stationary) {
          line("moto delle celle", "quasi ferme (${u.wind(m.speedKmh)})")
        } else {
          line("moto delle celle", "${u.wind(m.speedKmh)} da ${compassPoint(ctx.resources, m.fromDeg)} verso ${compassPoint(ctx.resources, m.towardDeg)}, ${m.pairsUsed} coppie di fotogrammi" + if (!m.agreement) ", in disaccordo" else "")
        }
      } ?: line("moto delle celle", "non stimabile")
      line("ETA", "solo la valutazione congiunta condivisa determina pioggia attuale e transizioni; nessuna ETA indipendente da questo diagnostico")
      line("confidenza euristica", "${reading.confidenceLabel}; non e' una probabilita' calibrata")
      line("natura", "RADAR_ESTIMATE, stima da immagini composite; assenza eco nella zona coperta non prova assenza di pioggia al suolo")
      line("note", reading.notes.joinToString("; "))
    }
  }
}

/** Gli orari dei fotogrammi disponibili: quanto indietro e quanto avanti guarda il radar. */
class RadarFramesTool : WeatherTool() {
  override val name = "radar_fotogrammi"
  override val group = ToolGroup.PRECIP
  override val description = "Gli orari dei fotogrammi radar disponibili (passato e previsione) e quando sono stati generati."
  override val parameters = Schema.obj(emptyMap())

  override suspend fun answer(args: JsonObject, ctx: ToolContext): String {
    val frames = try { ctx.sources.rainViewer.frames() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null } ?: return "radar non raggiungibile"
    // I fotogrammi sono del mondo intero: gli orari sono quelli della localita' in vista, come sullo schermo del radar.
    val local = ctx.selected?.let { ctx.atPlace(it, null) } ?: ctx
    return ToolText.build {
      line("fuso orario", local.zone.id)
      line("generato", local.timeLabel(frames.generatedMillis))
      line("passato", frames.past.joinToString(", ") { local.timeLabel(it.timeMillis) })
      line("previsione", if (frames.nowcast.isEmpty()) "nessuna" else frames.nowcast.joinToString(", ") { local.timeLabel(it.timeMillis) })
    }
  }
}
