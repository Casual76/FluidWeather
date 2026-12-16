package dev.pampa.fluidweather.wear

import androidx.annotation.StringRes
import dev.pampa.fluidweather.wear.contract.WatchSeverity

private val punctuation = Regex("[^\\p{L}]+")
private val qualifiers = Regex(
  """\b(yellow|orange|red|giall[oa]|arancione|ross[oa]|""" +
    """minor|moderate|severe|extreme|lieve|moderat[oa]|grave|estrem[oa]|""" +
    """warning|watch|advisory|statement|avviso|allerta|avvertimento)\b"""
)

// Prima le locuzioni specifiche. «Wind chill» indica freddo, «freezing rain» indica gelo.
// Anche i nomi reali di MeteoAlarm fuori dall'Italia: «coastalevent» (ES), «avalanches» (FR), «icy surfaces» (DE),
// «icing on ships» (NO), «gale», «gale-force gusts» (NO, DE).
private fun hazard(words: String, @StringRes label: Int) = Regex("""\b(?:$words)\b""") to label

private val hazards = listOf(
  hazard("coastal|coastalevents?|storm surge|high surf|mare|mareggiat[ae]|costier[oaie]", R.string.hazard_coast),
  hazard("flood(?:ing|s)?|pien[ae]|alluvion[ei]|inondazion[ei]|esondazion[ei]", R.string.hazard_flood),
  hazard("avalanches?|valanga|valanghe|slavin[ae]", R.string.hazard_avalanche),
  hazard("fire|wildfire|incendio?", R.string.hazard_fire),
  hazard("high temperatures?|heat|cald[oa]|calore|temperature elevate|alte temperature", R.string.hazard_heat),
  hazard("low temperatures?|wind chill|cold|fredd[oa]|basse temperature|temperature basse", R.string.hazard_cold),
  hazard("thunderstorms?|temporal[ei]|temporalesc(?:o|hi)", R.string.hazard_storm),
  hazard("winter storm|winter weather|blizzard|snow(?:fall)?|nev[ei]|nevicat[ae]", R.string.hazard_snow),
  hazard("ice|icy|icing|frost|freeze|freezing rain|gelo|gelat[ae]|ghiaccio|pioggia gelata", R.string.hazard_ice),
  hazard("rain(?:fall)?|piogg(?:ia|e)|precipitazioni", R.string.hazard_rain),
  hazard("winds?|gales?|gusts?|vent[oi]|raffiche", R.string.hazard_wind),
  hazard("fog|nebbia", R.string.hazard_fog),
)

/** Solo la sintesi a video è tradotta. La descrizione vocale mantiene il cap:event originale. */
@StringRes
internal fun hazardLabel(event: String, severity: WatchSeverity): Int {
  val words = event.lowercase().replace(punctuation, " ")
    .replace("red flag", "fire").replace(qualifiers, "").trim()
  return hazards.firstOrNull { it.first.containsMatchIn(words) }?.second ?: when (severity) {
    WatchSeverity.UNKNOWN -> R.string.complication_unknown
    WatchSeverity.MODERATE -> R.string.complication_moderate
    else -> severityLabel(severity)
  }
}
