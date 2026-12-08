package dev.pampa.fluidweather.core.ai

import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistPage

/**
 * Fotografia neutra della schermata meteo attualmente davanti all'utente, usata come unica fonte
 * sia per l'anteprima «Cosa vede Aria» sia per il payload `AiAssistPage` inviato a PampAI.
 */
data class AriaPageSnapshot(
  val placeLabel: String,
  val temperatureText: String? = null,
  val conditionText: String? = null,
  val highLowText: String? = null,
  val rainSummary: String? = null,
  val nowcastLine: String? = null,
  val airQualityLine: String? = null,
  val sunLine: String? = null,
  val activeSheetTitle: String? = null,
  val dataAgeLine: String? = null,
  val pageAddress: String? = null,
)

/** Costruisce l'`AiAssistPage` compatta della pagina Home/foglio aperto (max 8 righe, 2400 car.). */
object AriaPageBuilder {

  fun build(snapshot: AriaPageSnapshot): AiAssistPage {
    val cleanPlace = snapshot.placeLabel.trim().ifEmpty { "FluidWeather" }
    val title = listOfNotNull(cleanPlace, snapshot.temperatureText?.takeIf { it.isNotBlank() })
      .joinToString(" · ")
    val lines = buildList {
      val currentParts = listOfNotNull(
        snapshot.conditionText?.takeIf { it.isNotBlank() },
        snapshot.highLowText?.takeIf { it.isNotBlank() },
      )
      if (currentParts.isNotEmpty()) add(currentParts.joinToString(" · "))
      snapshot.rainSummary?.takeIf { it.isNotBlank() }?.let { add(it) }
      snapshot.nowcastLine?.takeIf { it.isNotBlank() }?.let { add(it) }
      snapshot.airQualityLine?.takeIf { it.isNotBlank() }?.let { add(it) }
      snapshot.sunLine?.takeIf { it.isNotBlank() }?.let { add(it) }
      snapshot.activeSheetTitle?.takeIf { it.isNotBlank() }?.let { add(it) }
      snapshot.dataAgeLine?.takeIf { it.isNotBlank() }?.let { add(it) }
    }
    return AiAssistPage(
      title = title,
      lines = lines,
      kind = "weather",
      address = snapshot.pageAddress,
    )
  }
}
