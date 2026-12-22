package dev.pampa.fluidweather.core.ai.tools

import dev.antigravity.fluidengine.ai.tools.Schema
import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.antigravity.fluidengine.ai.tools.ToolOutput
import dev.antigravity.fluidengine.ai.tools.ToolResultDetails
import dev.antigravity.fluidengine.ai.tools.ToolText
import dev.pampa.fluidweather.core.ai.data.WeatherPlaceResolver
import dev.antigravity.fluidengine.ai.tools.Args.str
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.weather.AlertCoverage
import dev.pampa.fluidweather.core.weather.CapResolution
import dev.pampa.fluidweather.strings.labelRes
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

/** Le allerte ufficiali (NWS negli USA, Meteoalarm in Europa) per il posto, senza reinterpretarle. */
class OfficialAlertsTool internal constructor(
  private val resolver: WeatherPlaceResolver,
  private val fetchAlerts: suspend (Double, Double, ToolContext) -> Pair<String?, CapResolution>,
) : WeatherTool() {
  constructor(resolver: WeatherPlaceResolver) : this(
    resolver = resolver,
    fetchAlerts = { lat, lon, ctx ->
      val context = try {
        ctx.sources.placeContext.resolve(lat, lon)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      }
      context?.countryCode to ctx.sources.officialAlerts.forPointResolved(
        lat, lon, context?.countryCode, context?.areaCandidates.orEmpty(),
      )
    },
  )

  override val name = "allerte_ufficiali"
  override val group = ToolGroup.ALERTS
  override val description = "Le allerte ufficiali attive per il posto (protezione civile / servizi nazionali): evento, severita', inizio e fine, area, fonte. Riportarle senza reinterpretarle."
  override val parameters = Schema.obj(Schema.placeParams())

  override suspend fun execute(args: JsonObject, ctx: ToolContext, execution: ToolExecution?): ToolOutput {
    val place = resolver.resolveFromArgs(args, ctx.selected)
      ?: return ToolOutput.error(ToolPhrases.PLACE_NOT_FOUND.removePrefix("errore:").trim())
    val (countryCode, resolution) = try {
      fetchAlerts(place.latitude, place.longitude, ctx)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      return ToolOutput.error(ToolFailure.ALERTS_UNAVAILABLE.text(ctx))
    }
    if (!countryCode.isNullOrBlank() && resolution.coverage == AlertCoverage.NOT_COVERED) {
      val message = if (ctx.locale.language == "it") {
        "Non ho un servizio di allerte ufficiali per il paese $countryCode. Non posso dire se ci sono allerte attive."
      } else {
        "I have no official alert service for country $countryCode. I cannot tell whether there are active alerts."
      }
      return ToolOutput(text = message, result = ToolResultDetails(outcome = ToolOutcome.COMPLETED))
    }
    if (countryCode.isNullOrBlank() || resolution.coverage != AlertCoverage.COVERED) {
      return ToolOutput.error(ToolFailure.ALERTS_UNAVAILABLE.text(ctx))
    }
    val active = resolution.active.filter { it.isActive(ctx.nowMillis) }
    if (active.isEmpty()) {
      val msg = if (ctx.locale.language == "it") {
        "nessuna allerta ufficiale attiva per ${place.label} (paese $countryCode)"
      } else {
        "No active official alerts for ${place.label} (country $countryCode)"
      }
      return ToolOutput(
        text = msg,
        result = ToolResultDetails(outcome = ToolOutcome.COMPLETED),
      )
    }
    // Il testo degli enti (descrizione, istruzioni) arriva al modello: e' testo di terzi, e la sessione lo sa.
    ctx.onThirdPartyText()
    val local = resolver.contextAt(place, ctx)
    val text = ToolText.build {
      line("luogo", place.label)
      line("fuso orario", local.zone.id)
      active.take(6).forEach { alert ->
        line("- ${alert.event}" + (alert.severity?.let { " [$it]" } ?: ""), alert.headline ?: "")
        alert.onsetMillis?.let { line("  da", local.dayTimeLabel(it)) }
        alert.expiresMillis?.let { line("  fino a", local.dayTimeLabel(it)) }
        alert.areaDescription?.let { line("  area", it.take(120)) }
        alert.description?.takeIf { it.isNotBlank() }?.let { line("  testo", it.replace('\n', ' ').take(240)) }
        alert.instruction?.takeIf { it.isNotBlank() }?.let { line("  istruzioni", it.replace('\n', ' ').take(160)) }
        alert.sentMillis?.let { line("  emessa", local.dayTimeLabel(it)) }
        line("  fonte", alert.source.label + (alert.sender?.let { " · $it" } ?: ""))
      }
      if (active.size > 6) line("(altre ${active.size - 6} allerte)")
    }
    // R36 · FW-05: le allerte stanno nella Home (il banner e il suo foglio), sul posto della domanda.
    val card = WeatherToolCards.weatherAlert(place.label, active, local.zone, open = WeatherCardLinks.open(WeatherCardPage.HOME, place))
    return ToolOutput(
      text = text,
      result = ToolResultDetails(
        outcome = ToolOutcome.COMPLETED,
        card = card,
      ),
    )
  }
}

/** Cosa fanno le notifiche dell'app: canali accesi, ultimo avviso del barometro, ultimo ciclo. */
class NotificationsStateTool : WeatherTool() {
  override val name = "notifiche_stato"
  override val group = ToolGroup.ALERTS
  override val description = "Lo stato delle notifiche dell'app: quali canali sono accesi, l'ultimo avviso del barometro inviato, l'ultimo inizio/fine pioggia notificato, l'ultimo ciclo in background."
  override val parameters = Schema.obj(emptyMap())

  override suspend fun answer(args: JsonObject, ctx: ToolContext): String {
    val settings = ctx.sources.notificationSettings.current()
    val ledger = ctx.sources.notificationLedger.current()
    return ToolText.build {
      line("canali", NotificationChannelKind.entries.joinToString(", ") { "${ctx.string(it.labelRes())}: ${if (settings.enabled(it)) "acceso" else "spento"}" })
      if (settings.dailySummary) line("riepilogo giornaliero", "alle ${"%02d:%02d".format(settings.summaryHour, settings.summaryMinute)}")
      ledger.nowcastAlertAtMillis?.let { at ->
        line("ultimo avviso del barometro", "${ctx.dayTimeLabel(at)}" + (ledger.nowcastAlertProbability?.let { " (${(it * 100).roundToInt()}%)" } ?: "") + if (ledger.nowcastAlertActive) ", ancora attivo" else ", rientrato")
      } ?: line("ultimo avviso del barometro", "nessuno")
      ledger.precipitationOnsetMillis?.let { line("ultimo inizio pioggia notificato", ctx.dayTimeLabel(it)) }
      ledger.precipitationEndMillis?.let { line("ultima fine pioggia notificata", ctx.dayTimeLabel(it)) }
      if (ledger.officialAlertIds.isNotEmpty()) line("allerte ufficiali gia' notificate", ledger.officialAlertIds.size)
      ledger.lastCycleAtMillis?.let { line("ultimo ciclo in background", "${ctx.dayTimeLabel(it)}" + (ledger.lastCycleNote?.let { n -> " · $n" } ?: "")) }
    }
  }
}
