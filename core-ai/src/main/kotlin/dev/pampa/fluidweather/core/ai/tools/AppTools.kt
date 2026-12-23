package dev.pampa.fluidweather.core.ai.tools

import dev.antigravity.fluidengine.ai.tools.Args.str
import dev.antigravity.fluidengine.ai.tools.ConfirmationText
import dev.antigravity.fluidengine.ai.tools.Schema
import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.ai.tools.ToolResultDetails
import dev.antigravity.fluidengine.ai.tools.ToolText
import dev.pampa.fluidweather.core.ai.data.PlaceSearchException
import dev.pampa.fluidweather.core.ai.data.WeatherPlaceResolver
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.strings.labelRes
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject

/** Cambia la localita' mostrata in home (subito, senza conferma). */
class SelectPlaceTool(private val resolver: WeatherPlaceResolver) : WeatherTool() {
  override val name = "seleziona_localita"
  override val group = ToolGroup.APP
  override val description = "Mostra in home un'altra localita' (salvata o nuova): la seleziona subito."
  override val parameters = Schema.obj(mapOf("luogo" to Schema.str("nome della localita', oppure 'qui' per la posizione attuale")), required = listOf("luogo"))

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    if (!ctx.actionsEnabled) return actionOutput(ActionOutcome.UNAVAILABLE, "", execution)
    val resolved = resolver.resolve(args.str("luogo"), ctx.selected)
      ?: return ToolOutput.error(ToolPhrases.PLACE_NOT_FOUND.removePrefix("errore:").trim())
    val place = when {
      resolved.isGps -> Place.gps()
      resolved.placeId != null -> ctx.sources.savedLocations.places.first().firstOrNull { it.id == resolved.placeId }
        ?: return ToolOutput.error(ToolPhrases.PLACE_NOT_FOUND.removePrefix("errore:").trim())
      else -> return ToolOutput("\"${resolved.label}\" non e' fra le localita' salvate: usa salva_luogo prima, oppure l'utente la cerca dalla pillola")
    }
    return actionOutput(ctx.actions.perform(AssistantAction.SelectPlace(place)), "fatto: in home ora c'e' ${resolved.label}", execution)
  }
}

/** Apre una pagina o la pagina di dettaglio di un widget (subito). */
class OpenPageTool : WeatherTool() {
  override val name = "apri"
  override val group = ToolGroup.APP
  override val description = "Apre una pagina dell'app: radar, benchmark, segnalazione, impostazioni, impostazioni-ia, oppure la pagina di un widget (nowcast, orario, giornaliero, precipitazioni, pressione, aria, sole, luna, dettagli). " +
    "Con l'utente usa i nomi che legge nell'app: benchmark e' «Precisione delle fonti» («Source accuracy»), nowcast e' «Previsione del barometro» («Barometer forecast»)."
  override val parameters = Schema.obj(mapOf("pagina" to Schema.str("cosa aprire", OpenTarget.entries.map { it.id })), required = listOf("pagina"))

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    if (!ctx.actionsEnabled) return actionOutput(ActionOutcome.UNAVAILABLE, "", execution)
    val target = OpenTarget.fromId(args.str("pagina")) ?: return ToolOutput.error("pagina sconosciuta")
    // Il nome che c'e' scritto in cima alla pagina, non quello interno: l'assistente lo ripete all'utente.
    val title = runCatching { ctx.string(target.titleRes()) }.getOrElse { target.id }
    return actionOutput(ctx.actions.perform(AssistantAction.Open(target)), "fatto: aperto \"$title\"", execution)
  }
}

/** Avvia le misure ravvicinate del barometro (con conferma). */
class StartBurstTool internal constructor(
  private val burstRunning: (ToolContext) -> Boolean,
  private val calibrationRunning: (ToolContext) -> Boolean,
) : WeatherTool() {
  constructor() : this(
    burstRunning = { ctx -> ctx.sources.manualBurst.progress.value != null },
    calibrationRunning = { ctx -> ctx.sources.calibrationController.progress.value != null },
  )

  override val name = "avvia_raffica"
  override val group = ToolGroup.APP
  override val description = "Avvia le misure ravvicinate del barometro (5 minuti, una lettura al secondo) per un verdetto piu' preciso. Chiede conferma all'utente."
  override val parameters = Schema.obj(emptyMap())

  override suspend fun describe(args: JsonObject, ctx: ToolContext): ConfirmationText = if (ctx.isItalian) {
    ConfirmationText(
      title = "Avvia le misure ravvicinate del barometro",
      detail = "Una lettura al secondo per cinque minuti, per una previsione più precisa",
    )
  } else {
    ConfirmationText(
      title = "Start close barometer readings",
      detail = "One reading a second for five minutes, for a sharper forecast",
    )
  }

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    if (!ctx.actionsEnabled) return actionOutput(ActionOutcome.UNAVAILABLE, "", execution)
    if (burstRunning(ctx)) {
      return ToolOutput("le misure ravvicinate sono gia' in corso", result = ToolResultDetails(ToolOutcome.COMPLETED))
    }
    if (calibrationRunning(ctx)) {
      return ToolOutput("la taratura iniziale e' in corso: le misure ravvicinate non servono adesso", result = ToolResultDetails(ToolOutcome.COMPLETED))
    }
    return actionOutput(ctx.actions.perform(AssistantAction.StartBurst), "fatto: misure ravvicinate avviate, dureranno 5 minuti", execution)
  }
}

/** Registra un'osservazione del momento (con conferma): la verita' che tara il barometro. */
class RecordObservationTool : WeatherTool() {
  override val name = "registra_osservazione"
  override val group = ToolGroup.APP
  override val description = "Registra cosa l'utente vede adesso dal vivo (sereno, nuvoloso, pioggia, neve...): alimenta la taratura del barometro. Chiede conferma."
  override val parameters = Schema.obj(
    mapOf("condizione" to Schema.str("la condizione osservata", ObservedCondition.entries.map { it.name.lowercase() })),
    required = listOf("condizione"),
  )

  override suspend fun describe(args: JsonObject, ctx: ToolContext): ConfirmationText {
    val raw = args.str("condizione")?.uppercase()
    val condition = ObservedCondition.entries.firstOrNull { it.name == raw }
    val label = condition?.let { runCatching { ctx.string(it.labelRes()) }.getOrNull() }
      ?: condition?.name?.lowercase()?.replace('_', ' ')
    return if (ctx.isItalian) {
      ConfirmationText(
        title = if (label != null) "Registra osservazione: $label" else "Registra un'osservazione meteo",
        detail = "Aggiorna la verifica locale del barometro",
      )
    } else {
      ConfirmationText(
        title = if (label != null) "Record observation: $label" else "Record a weather observation",
        detail = "Updates local barometer verification",
      )
    }
  }

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    if (!ctx.actionsEnabled) return actionOutput(ActionOutcome.UNAVAILABLE, "", execution)
    val raw = args.str("condizione")?.uppercase() ?: return ToolOutput.error("manca la condizione")
    val condition = ObservedCondition.entries.firstOrNull { it.name == raw } ?: return ToolOutput.error("condizione sconosciuta")
    val label = runCatching { ctx.string(condition.labelRes()) }.getOrElse { condition.name.lowercase() }
    return actionOutput(
      ctx.actions.perform(AssistantAction.RecordObservation(condition)), "fatto: registrato \"$label\"", execution,
      actionsOffText = ToolFailure.OBSERVATION_NO_POSITION.text(ctx),
    )
  }
}

/** Salva una localita' nuova (con conferma): `describe()` ed `execute()` condividono `resolveTarget()`. */
class SavePlaceTool internal constructor(
  private val resolver: WeatherPlaceResolver,
  private val savedPlaces: suspend (ToolContext) -> List<Place>,
) : WeatherTool() {
  constructor(resolver: WeatherPlaceResolver) : this(
    resolver = resolver,
    savedPlaces = { ctx -> ctx.sources.savedLocations.places.first() },
  )

  internal sealed interface SaveTarget {
    data class Resolved(val place: Place, val alreadySaved: Boolean) : SaveTarget
    data object MissingName : SaveTarget
    data object NotFound : SaveTarget
    data class NotSearched(val failure: ToolFailure) : SaveTarget
  }

  override val name = "salva_luogo"
  override val group = ToolGroup.APP
  override val description = "Salva una localita' fra quelle dell'utente, cercandola per nome. Chiede conferma."
  override val parameters = Schema.obj(mapOf("nome" to Schema.str("nome del posto")), required = listOf("nome"))

  internal suspend fun resolveTarget(args: JsonObject, ctx: ToolContext): SaveTarget {
    val query = args.str("nome")?.trim()?.takeIf { it.isNotEmpty() } ?: return SaveTarget.MissingName
    val found = try {
      resolver.search(query, limit = 1).firstOrNull() ?: return SaveTarget.NotFound
    } catch (unreachable: PlaceSearchException) {
      return SaveTarget.NotSearched(ToolFailure.of(unreachable))
    }
    val already = savedPlaces(ctx).any { !it.isGps && it.id == found.id }
    return SaveTarget.Resolved(found, already)
  }

  override suspend fun describe(args: JsonObject, ctx: ToolContext): ConfirmationText = when (val target = resolveTarget(args, ctx)) {
    is SaveTarget.Resolved -> {
      val cleanName = WeatherToolCards.cleanText(target.place.name, 80) ?: target.place.name
      val cleanRegion = WeatherToolCards.cleanText(target.place.region, 80)
      if (target.alreadySaved) {
        if (ctx.isItalian) {
          ConfirmationText(
            title = "«$cleanName» è già nelle località salvate",
            detail = "Nessuna modifica verrà applicata",
          )
        } else {
          ConfirmationText(
            title = "\"$cleanName\" is already in saved places",
            detail = "No changes will be made",
          )
        }
      } else if (ctx.isItalian) {
        ConfirmationText(
          title = "Salva «$cleanName» nelle località",
          detail = listOfNotNull(cleanRegion, "Verrà aggiunta alle località salvate in FluidWeather").joinToString(" · "),
        )
      } else {
        ConfirmationText(
          title = "Save \"$cleanName\" to places",
          detail = listOfNotNull(cleanRegion, "It will be added to your saved places in FluidWeather").joinToString(" · "),
        )
      }
    }
    is SaveTarget.NotSearched ->
      ConfirmationText(if (ctx.isItalian) "Nessuna località verrà salvata" else "No place will be saved", target.failure.text(ctx))
    SaveTarget.MissingName, SaveTarget.NotFound -> if (ctx.isItalian) {
      ConfirmationText("Località non trovata", "Nessuna località verrà salvata")
    } else {
      ConfirmationText("Place not found", "No place will be saved")
    }
  }

  private fun targetKey(target: SaveTarget): String = when (target) {
    is SaveTarget.Resolved -> "save:${target.place.id}:${target.alreadySaved}"
    SaveTarget.MissingName -> "save:missing"
    SaveTarget.NotFound -> "save:not_found"
    is SaveTarget.NotSearched -> "save:not_searched"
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
      SaveTarget.MissingName -> ToolOutput.error(ToolFailure.MISSING_NAME.text(ctx))
      SaveTarget.NotFound -> ToolOutput.error(ToolFailure.SEARCH_EMPTY.text(ctx))
      is SaveTarget.NotSearched -> ToolOutput.error(target.failure.text(ctx))
      is SaveTarget.Resolved -> {
        val found = target.place
        val card = WeatherToolCards.placesPlace(found.name, found.latitude, found.longitude, found.region)
        if (target.alreadySaved) {
          ToolOutput(
            text = "${found.name} e' gia' salvata",
            result = ToolResultDetails(outcome = ToolOutcome.COMPLETED, card = card),
          )
        } else {
          actionOutput(
            outcome = ctx.actions.perform(AssistantAction.SavePlace(found)),
            doneText = "fatto: salvata ${found.name}${found.region?.let { ", $it" } ?: ""}",
            execution = execution,
            card = card,
          )
        }
      }
    }
  }
}

/** Le ultime osservazioni registrate dall'utente (lettura, sempre disponibile). */
class RecentObservationsTool : WeatherTool() {
  override val name = "osservazioni_recenti"
  override val group = ToolGroup.APP
  override val description = "Le ultime osservazioni dal vivo registrate dall'utente (cosa ha visto e quando)."
  override val parameters = Schema.obj(emptyMap())

  override suspend fun answer(args: JsonObject, ctx: ToolContext): String {
    val recent = ctx.sources.observations.recent(10).first()
    if (recent.isEmpty()) return "nessuna osservazione registrata"
    return ToolText.build {
      recent.forEach { line("- ${ctx.dayTimeLabel(it.timestampMillis)}: ${ctx.string(it.condition.labelRes())}" + (it.placeName?.let { p -> " a $p" } ?: "")) }
    }
  }
}
