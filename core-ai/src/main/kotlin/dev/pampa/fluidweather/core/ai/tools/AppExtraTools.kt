package dev.pampa.fluidweather.core.ai.tools

import dev.antigravity.fluidengine.ai.tools.Args.str
import dev.antigravity.fluidengine.ai.tools.ConfirmationText
import dev.antigravity.fluidengine.ai.tools.Schema
import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.ai.tools.ToolResultDetails
import dev.antigravity.fluidengine.ai.tools.ToolText
import dev.pampa.fluidweather.core.ai.data.WeatherPlaceResolver
import dev.pampa.fluidweather.core.model.CalibrationOutcome
import dev.pampa.fluidweather.core.model.CalibrationRecord
import dev.pampa.fluidweather.core.model.DistanceUnit
import dev.pampa.fluidweather.core.model.Observation
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.PrecipitationUnit
import dev.pampa.fluidweather.core.model.PressureUnit
import dev.pampa.fluidweather.core.model.TemperatureUnit
import dev.pampa.fluidweather.core.model.WindUnit
import dev.pampa.fluidweather.core.sensor.CalibrationController
import dev.pampa.fluidweather.strings.TimeFormats
import dev.pampa.fluidweather.strings.labelRes
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject

/** Le unita' di misura dell'utente: leggerle, e cambiarle quando lo chiede. */
class UnitsTool : WeatherTool() {
  override val name = "unita_imposta"
  override val group = ToolGroup.APP
  override val description = "Legge o cambia le unita' di misura dell'app: temperatura (celsius/fahrenheit), vento (kmh/ms/mph/nodi/beaufort), pressione (hpa/mbar/mmhg/inhg), pioggia (mm/pollici), distanza (km/miglia). Senza argomenti dice quelle in uso."
  override val parameters = Schema.obj(
    mapOf(
      "grandezza" to Schema.str("cosa cambiare", listOf("temperatura", "vento", "pressione", "pioggia", "distanza")),
      "unita" to Schema.str("la nuova unita' (es. celsius, fahrenheit, kmh, mph, hpa, mmhg, mm, pollici, km, miglia); \"automatica\" torna a quella del paese"),
    ),
  )

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    val kind = args.str("grandezza")
    val unit = args.str("unita")
    if (kind == null || unit == null) {
      val current = ctx.sources.unitsStore.current()
      val text = ToolText.build {
        line("temperatura", current.temperature.name.lowercase())
        line("vento", current.wind.name.lowercase())
        line("pressione", current.pressure.name.lowercase())
        line("pioggia", current.precipitation.name.lowercase())
        line("distanza", current.distance.name.lowercase())
        line("nota", "per cambiarne una: unita_imposta(grandezza=\"temperatura\", unita=\"fahrenheit\")")
      }
      return ToolOutput(text, result = ToolResultDetails(ToolOutcome.COMPLETED))
    }
    if (!ctx.actionsEnabled) return actionOutput(ActionOutcome.UNAVAILABLE, "", execution)
    val normalized = unit.lowercase().trim()
    val auto = normalized.startsWith("autom") || normalized == "paese" || normalized == "default"
    val action = when (kind.lowercase().trim()) {
      "temperatura" -> AssistantAction.SetUnit("temperatura", if (auto) null else temperature(normalized) ?: return ToolOutput.error("unita' di temperatura sconosciuta (celsius, fahrenheit)"))
      "vento" -> AssistantAction.SetUnit("vento", if (auto) null else wind(normalized) ?: return ToolOutput.error("unita' di vento sconosciuta (kmh, ms, mph, nodi, beaufort)"))
      "pressione" -> AssistantAction.SetUnit("pressione", if (auto) null else pressure(normalized) ?: return ToolOutput.error("unita' di pressione sconosciuta (hpa, mbar, mmhg, inhg)"))
      "pioggia" -> AssistantAction.SetUnit("pioggia", if (auto) null else precipitation(normalized) ?: return ToolOutput.error("unita' di pioggia sconosciuta (mm, pollici)"))
      "distanza" -> AssistantAction.SetUnit("distanza", if (auto) null else distance(normalized) ?: return ToolOutput.error("unita' di distanza sconosciuta (km, miglia)"))
      else -> return ToolOutput.error("grandezza sconosciuta (temperatura, vento, pressione, pioggia, distanza)")
    }
    // Parser accepts convenient prefixes; the receipt must use the canonical enum, never the
    // remainder of a model-supplied string such as "celsius\n<invented weather>".
    return actionOutput(
      outcome = ctx.actions.perform(action),
      doneText = "fatto: ${action.kind} ora in ${action.unitName?.lowercase() ?: "unita' del paese"}",
      execution = execution,
    )
  }

  private fun temperature(raw: String) = when {
    raw.startsWith("c") -> TemperatureUnit.CELSIUS.name
    raw.startsWith("f") -> TemperatureUnit.FAHRENHEIT.name
    else -> null
  }

  private fun wind(raw: String) = when {
    raw.startsWith("km") -> WindUnit.KMH.name
    raw == "ms" || raw.startsWith("m/s") || raw.startsWith("metri") -> WindUnit.MS.name
    raw.startsWith("mph") || raw.startsWith("migl") -> WindUnit.MPH.name
    raw.startsWith("nod") || raw.startsWith("knot") -> WindUnit.KNOTS.name
    raw.startsWith("beau") -> WindUnit.BEAUFORT.name
    else -> null
  }

  private fun pressure(raw: String) = when {
    raw.startsWith("hpa") -> PressureUnit.HPA.name
    raw.startsWith("mbar") || raw.startsWith("millibar") -> PressureUnit.MBAR.name
    raw.startsWith("mmhg") || raw.startsWith("mm hg") -> PressureUnit.MMHG.name
    raw.startsWith("inhg") || raw.startsWith("in hg") || raw.startsWith("polli") -> PressureUnit.INHG.name
    else -> null
  }

  private fun precipitation(raw: String) = when {
    raw.startsWith("mm") || raw.startsWith("milli") -> PrecipitationUnit.MM.name
    raw.startsWith("poll") || raw.startsWith("inch") -> PrecipitationUnit.INCH.name
    else -> null
  }

  private fun distance(raw: String) = when {
    raw.startsWith("km") || raw.startsWith("chilo") -> DistanceUnit.KM.name
    raw.startsWith("migl") || raw.startsWith("mile") -> DistanceUnit.MILES.name
    else -> null
  }
}

/** Toglie una localita' dai preferiti (con conferma: `describe()` ed `execute()` condividono `resolveTarget()`). */
class RemovePlaceTool internal constructor(
  private val resolver: WeatherPlaceResolver,
  private val savedPlaces: suspend (ToolContext) -> List<Place>,
) : WeatherTool() {
  constructor(resolver: WeatherPlaceResolver) : this(
    resolver = resolver,
    savedPlaces = { ctx -> ctx.sources.savedLocations.places.first() },
  )

  internal sealed interface RemoveTarget {
    data class Resolved(val place: Place) : RemoveTarget
    data class Ambiguous(val matches: List<Place>) : RemoveTarget
    data object MissingQuery : RemoveTarget
    data object Empty : RemoveTarget
    data object NotFound : RemoveTarget
  }

  override val name = "localita_rimuovi"
  override val group = ToolGroup.APP
  override val description = "Toglie una localita' dall'elenco di quelle salvate. Chiede conferma."
  override val parameters = Schema.obj(mapOf("luogo" to Schema.str("il nome della localita' salvata da togliere")), required = listOf("luogo"))

  internal suspend fun resolveTarget(args: JsonObject, ctx: ToolContext): RemoveTarget {
    val query = args.str("luogo")?.trim()?.takeIf { it.isNotEmpty() } ?: return RemoveTarget.MissingQuery
    val saved = savedPlaces(ctx).filter { !it.isGps }
    if (saved.isEmpty()) return RemoveTarget.Empty
    val exact = saved.filter { it.name.equals(query, ignoreCase = true) }
    if (exact.size == 1) return RemoveTarget.Resolved(exact.single())
    if (exact.size > 1) return RemoveTarget.Ambiguous(exact)
    val partial = saved.filter { it.name.contains(query, ignoreCase = true) }
    return when (partial.size) {
      0 -> RemoveTarget.NotFound
      1 -> RemoveTarget.Resolved(partial.single())
      else -> RemoveTarget.Ambiguous(partial)
    }
  }

  override suspend fun describe(args: JsonObject, ctx: ToolContext): ConfirmationText = when (val target = resolveTarget(args, ctx)) {
    is RemoveTarget.Resolved -> {
      val cleanName = WeatherToolCards.cleanText(target.place.name, 80) ?: target.place.name
      val cleanRegion = WeatherToolCards.cleanText(target.place.region, 80)
      if (ctx.isItalian) {
        ConfirmationText(
          title = "Rimuovi «$cleanName» dalle località salvate",
          detail = listOfNotNull(cleanRegion, "Potrai aggiungerla di nuovo in qualsiasi momento").joinToString(" · "),
        )
      } else {
        ConfirmationText(
          title = "Remove \"$cleanName\" from saved places",
          detail = listOfNotNull(cleanRegion, "You can add it back at any time").joinToString(" · "),
        )
      }
    }
    is RemoveTarget.Ambiguous -> {
      val candidates = target.matches.take(4).mapNotNull { WeatherToolCards.cleanText(it.name, 60) }.joinToString(", ")
      if (ctx.isItalian) {
        ConfirmationText("Località ambigua: nessuna rimozione", "Corrispondenze: $candidates")
      } else {
        ConfirmationText("Ambiguous place: nothing will be removed", "Matches: $candidates")
      }
    }
    RemoveTarget.Empty -> if (ctx.isItalian) {
      ConfirmationText("Nessuna località salvata", "Nessuna modifica verrà applicata")
    } else {
      ConfirmationText("No saved places", "No changes will be made")
    }
    RemoveTarget.MissingQuery, RemoveTarget.NotFound -> if (ctx.isItalian) {
      ConfirmationText("Località non trovata tra quelle salvate", "Nessuna modifica verrà applicata")
    } else {
      ConfirmationText("Place not found in saved places", "No changes will be made")
    }
  }

  private fun targetKey(target: RemoveTarget): String = when (target) {
    is RemoveTarget.Resolved -> "place:${target.place.id}:${target.place.name}"
    is RemoveTarget.Ambiguous -> "place:ambiguous:${target.matches.joinToString(",") { it.id.toString() }}"
    RemoveTarget.Empty -> "place:empty"
    RemoveTarget.MissingQuery -> "place:missing"
    RemoveTarget.NotFound -> "place:not_found"
  }

  override suspend fun confirmationTargetKey(args: JsonObject, ctx: ToolContext): String =
    targetKey(resolveTarget(args, ctx))

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    if (!ctx.actionsEnabled) return actionOutput(ActionOutcome.UNAVAILABLE, "", execution)
    val target = resolveTarget(args, ctx)
    if (ctx.expectedTargetKey != null && targetKey(target) != ctx.expectedTargetKey) {
      return ToolOutput.error(
        if (ctx.isItalian) "L'elemento da confermare e' cambiato: ripeti la richiesta"
        else "The target to confirm has changed: please repeat the request",
      )
    }
    return when (target) {
      RemoveTarget.MissingQuery -> ToolOutput.error(if (ctx.isItalian) "dimmi quale località rimuovere" else "specify which saved place to remove")
      RemoveTarget.Empty -> ToolOutput.error(if (ctx.isItalian) "non ci sono località salvate" else "there are no saved places")
      RemoveTarget.NotFound -> ToolOutput.error(ToolFailure.NOT_SAVED.text(ctx))
      is RemoveTarget.Ambiguous -> {
        val names = target.matches.take(4).mapNotNull { WeatherToolCards.cleanText(it.name, 60) }.joinToString(", ")
        ToolOutput.error(
          if (ctx.isItalian) "più località corrispondono ($names): specifica il nome completo"
          else "multiple saved places match ($names): specify the full name",
        )
      }
      is RemoveTarget.Resolved -> {
        val place = target.place
        actionOutput(
          outcome = ctx.actions.perform(AssistantAction.RemovePlace(place.id, place.name)),
          doneText = "fatto: ${place.name} tolta dalle localita' salvate",
          execution = execution,
        )
      }
    }
  }
}

/** Cancella un'osservazione registrata (con conferma: `describe()` ed `execute()` condividono `resolveTarget()`). */
class DeleteObservationTool internal constructor(
  private val recentObservations: suspend (ToolContext) -> List<Observation>,
) : WeatherTool() {
  constructor() : this(
    recentObservations = { ctx -> ctx.sources.observations.recent(20).first() },
  )

  internal sealed interface ObservationTarget {
    data class Resolved(val observation: Observation) : ObservationTarget
    data class Ambiguous(val matches: List<Observation>) : ObservationTarget
    data object Empty : ObservationTarget
    data object NotFound : ObservationTarget
  }

  override val name = "osservazione_elimina"
  override val group = ToolGroup.APP
  override val description = "Cancella un'osservazione registrata (quella piu' recente, o quella di un momento preciso). Chiede conferma."
  override val parameters = Schema.obj(mapOf("quale" to Schema.str("\"ultima\" / \"last\" per la piu' recente, oppure l'ora esatta dell'osservazione (es. 14:30)")))

  internal suspend fun resolveTarget(args: JsonObject, ctx: ToolContext): ObservationTarget {
    val recent = recentObservations(ctx)
    if (recent.isEmpty()) return ObservationTarget.Empty
    val which = args.str("quale")?.lowercase(Locale.ROOT)?.trim()
    if (which.isNullOrEmpty() || which in LATEST_KEYWORDS || which.startsWith("ultim")) {
      return ObservationTarget.Resolved(recent.first())
    }
    val exact = recent.filter { TimeFormats.time(it.timestampMillis, ctx.zone, ctx.locale).equals(which, ignoreCase = true) }
    if (exact.size == 1) return ObservationTarget.Resolved(exact.single())
    if (exact.size > 1) return ObservationTarget.Ambiguous(exact)
    val partial = recent.filter { TimeFormats.time(it.timestampMillis, ctx.zone, ctx.locale).contains(which, ignoreCase = true) }
    return when (partial.size) {
      0 -> ObservationTarget.NotFound
      1 -> ObservationTarget.Resolved(partial.single())
      else -> ObservationTarget.Ambiguous(partial)
    }
  }

  private fun labelFor(obs: Observation, ctx: ToolContext): String {
    val cond = kotlin.runCatching { ctx.string(obs.condition.labelRes()) }
      .getOrElse { obs.condition.name.lowercase(Locale.ROOT).replace('_', ' ') }
    return "${TimeFormats.dayTime(obs.timestampMillis, ctx.zone, ctx.locale)} · $cond"
  }

  override suspend fun describe(args: JsonObject, ctx: ToolContext): ConfirmationText = when (val target = resolveTarget(args, ctx)) {
    is ObservationTarget.Resolved -> {
      val label = labelFor(target.observation, ctx)
      if (ctx.isItalian) {
        ConfirmationText(title = "Elimina osservazione", detail = label)
      } else {
        ConfirmationText(title = "Delete observation", detail = label)
      }
    }
    is ObservationTarget.Ambiguous -> {
      val times = target.matches.take(4).joinToString(", ") { TimeFormats.dayTime(it.timestampMillis, ctx.zone, ctx.locale) }
      if (ctx.isItalian) {
        ConfirmationText("Osservazione ambigua: nessuna eliminazione", "Corrispondenze: $times")
      } else {
        ConfirmationText("Ambiguous observation: nothing will be deleted", "Matches: $times")
      }
    }
    ObservationTarget.Empty -> if (ctx.isItalian) {
      ConfirmationText("Nessuna osservazione registrata", "Nessuna eliminazione verrà eseguita")
    } else {
      ConfirmationText("No recorded observations", "Nothing will be deleted")
    }
    ObservationTarget.NotFound -> if (ctx.isItalian) {
      ConfirmationText("Osservazione non trovata", "Nessuna eliminazione verrà eseguita")
    } else {
      ConfirmationText("Observation not found", "Nothing will be deleted")
    }
  }

  private fun targetKey(target: ObservationTarget): String = when (target) {
    is ObservationTarget.Resolved -> "obs:${target.observation.id}:${target.observation.timestampMillis}:${target.observation.condition.name}"
    is ObservationTarget.Ambiguous -> "obs:ambiguous:${target.matches.joinToString(",") { it.id.toString() }}"
    ObservationTarget.Empty -> "obs:empty"
    ObservationTarget.NotFound -> "obs:not_found"
  }

  override suspend fun confirmationTargetKey(args: JsonObject, ctx: ToolContext): String =
    targetKey(resolveTarget(args, ctx))

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    if (!ctx.actionsEnabled) return actionOutput(ActionOutcome.UNAVAILABLE, "", execution)
    val target = resolveTarget(args, ctx)
    if (ctx.expectedTargetKey != null && targetKey(target) != ctx.expectedTargetKey) {
      return ToolOutput.error(
        if (ctx.isItalian) "L'elemento da confermare e' cambiato: ripeti la richiesta"
        else "The target to confirm has changed: please repeat the request",
      )
    }
    return when (target) {
      ObservationTarget.Empty -> ToolOutput.error(if (ctx.isItalian) "non ci sono osservazioni registrate" else "there are no recorded observations")
      ObservationTarget.NotFound -> ToolOutput.error(ToolFailure.OBSERVATION_MISSING.text(ctx))
      is ObservationTarget.Ambiguous -> {
        val times = target.matches.take(4).joinToString(", ") { TimeFormats.dayTime(it.timestampMillis, ctx.zone, ctx.locale) }
        ToolOutput.error(
          if (ctx.isItalian) "più osservazioni corrispondono ($times): indica l'ora esatta"
          else "multiple observations match ($times): specify the exact time",
        )
      }
      is ObservationTarget.Resolved -> {
        val obs = target.observation
        val label = labelFor(obs, ctx)
        actionOutput(
          outcome = ctx.actions.perform(AssistantAction.DeleteObservation(obs.id, label)),
          doneText = "fatto: osservazione del $label cancellata",
          execution = execution,
        )
      }
    }
  }

  private companion object {
    val LATEST_KEYWORDS = setOf("ultima", "ultimo", "ultime", "l'ultima", "l'ultimo", "last", "latest", "recent", "most recent")
  }
}

/** A che punto e' la taratura del barometro: una lettura, quindi senza conferma. La avvia [StartCalibrationTool]. */
class CalibrationStateTool internal constructor(
  private val loadState: suspend (ToolContext) -> Pair<CalibrationRecord?, CalibrationController.Progress?>,
) : WeatherTool() {
  constructor() : this(
    loadState = { ctx -> ctx.sources.calibrationStore.current() to ctx.sources.calibrationController.progress.value },
  )

  override val name = "calibrazione_stato"
  override val group = ToolGroup.NOWCAST
  override val description = "Lo stato della taratura del barometro (fatta o no, quanto e' affidabile, quando). Serve quando il nowcast sembra sbagliato."
  override val parameters = Schema.obj(emptyMap())

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    val (record, progress) = loadState(ctx)
    val text = ToolText.build {
      if (progress != null) {
        line("taratura in corso", "${progress.completedSeconds} secondi su ${progress.totalSeconds}")
      }
      if (record == null) {
        line("taratura", "mai fatta: il barometro usa la pressione grezza del sensore")
        line("nota", "si avvia con avvia_taratura")
        return@build
      }
      line("taratura", "fatta")
      line("scarto corretto", String.format(Locale.ROOT, "%+.2f hPa", record.biasHpa))
      line("affidabilita'", "${(record.confidence * 100).roundToInt()}%")
      line("quando", TimeFormats.dayTime(record.measuredAtMillis ?: record.calibratedAtMillis, ctx.zone, ctx.locale))
      line("letture usate", record.sampleCount)
      record.altitudeMeters?.let { line("quota stimata", "${it.roundToInt()} m") }
      if (record.segmentCount > 1) {
        line("tratti fermi", record.segmentCount)
        line("dispersione fra i tratti", String.format(Locale.ROOT, "%.2f hPa", record.spreadHpa))
      }
      ctx.sources.calibrationController.lastOutcome.value
        ?.takeIf { it != CalibrationOutcome.OK }
        ?.let { line("ultimo esito", it.name.lowercase().replace('_', ' ')) }
      ctx.sources.calibrationStore.pendingBurst.first()?.let {
        line("in sospeso", "una raffica e' in archivio e aspetta il riferimento dei provider")
      }
    }
    return ToolOutput(text, result = ToolResultDetails(ToolOutcome.COMPLETED))
  }
}

/** Avvia una nuova taratura del barometro (con conferma). */
class StartCalibrationTool internal constructor(
  private val progress: (ToolContext) -> CalibrationController.Progress?,
) : WeatherTool() {
  constructor() : this(progress = { ctx -> ctx.sources.calibrationController.progress.value })

  override val name = "avvia_taratura"
  override val group = ToolGroup.APP
  override val description = "Avvia una nuova taratura del barometro (circa 10 minuti a telefono fermo). Chiede conferma all'utente. Lo stato si legge con calibrazione_stato."
  override val parameters = Schema.obj(emptyMap())

  override suspend fun describe(args: JsonObject, ctx: ToolContext): ConfirmationText = if (ctx.isItalian) {
    ConfirmationText("Avvia la taratura del barometro", "Circa 10 minuti di letture in sottofondo a telefono fermo")
  } else {
    ConfirmationText("Start barometer calibration", "About 10 minutes of background readings while still")
  }

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    if (!ctx.actionsEnabled) return actionOutput(ActionOutcome.UNAVAILABLE, "", execution)
    progress(ctx)?.let {
      return ToolOutput(
        "la taratura e' gia' in corso: ${it.completedSeconds} secondi su ${it.totalSeconds}",
        result = ToolResultDetails(ToolOutcome.COMPLETED),
      )
    }
    return actionOutput(
      outcome = ctx.actions.perform(AssistantAction.StartCalibration),
      doneText = "fatto: taratura avviata, tieni il telefono fermo per qualche minuto",
      execution = execution,
    )
  }
}
