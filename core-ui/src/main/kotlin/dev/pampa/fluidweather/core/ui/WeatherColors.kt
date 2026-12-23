package dev.pampa.fluidweather.core.ui

import androidx.compose.ui.graphics.Color
import dev.pampa.fluidweather.core.model.AqiBand
import dev.pampa.fluidweather.core.model.OfficialAlertLevel
import dev.pampa.fluidweather.core.model.WeatherKind

/**
 * Token colore semantici di FluidWeather per grafici, gauge, chip decisionali, radar e allerte.
 *
 * Tutti calibrati per leggibilita' >= 3:1 (elementi grafici) su superfici scure e pannelli di vetro
 * della Home e dei fogli dettaglio; i componenti Fluid 4.0 (`FluidLineChart`, `FluidGauge`)
 * verificano inoltre il contrasto automaticamente tramite `legibleFill`.
 */
object WeatherColors {

  /** Precipitazioni. L'azzurro e' solo loro: la temperatura ha [TemperatureColors], le altre misure i colori qui sotto. */
  val Rain: Color = Color(0xFF6FAAE8)
  val RainLight: Color = Color(0xFF8FC7F0)
  val RainHeavy: Color = Color(0xFF4A88CC)

  /** Le altre misure, ognuna col suo colore: sobrio, e lontano dall'azzurro della pioggia. La visibilita' ha [Fog]. */
  val Pressure: Color = Color(0xFFD3A9C6)
  val Wind: Color = Color(0xFFB4C7A6)
  val Humidity: Color = Color(0xFFE6B5A1)

  /** Neve / ghiaccio. */
  val Snow: Color = Color(0xFFDCE8F4)
  val SnowHeavy: Color = Color(0xFFC8DCF0)

  /** Temporale / scariche. */
  val Storm: Color = Color(0xFFB99AE8)

  /** Sole / UV / crepuscolo / avvisi moderati. */
  val Sun: Color = Color(0xFFF6C750)
  val SunSoft: Color = Color(0xFFE8C878)
  val Twilight: Color = Color(0xFFF0A860)
  val Warning: Color = Color(0xFFF0C060)
  val AlertHigh: Color = Color(0xFFF09060)

  /** Esito favorevole / finestra asciutta / aria buona. */
  val Positive: Color = Color(0xFF6FD58C)

  /** Pericolo / allerta grave / aria molto scarsa. */
  val Danger: Color = Color(0xFFE06060)
  val Extreme: Color = Color(0xFFD06A98)

  /** Neutri atmosferici per icone meteo. */
  val Moon: Color = Color(0xFFDCE3F2)
  val Cloud: Color = Color(0xFFB8C2CE)
  val CloudLight: Color = Color(0xFFD8DEE8)
  val Fog: Color = Color(0xFFAEB6C2)
  val Sleet: Color = Color(0xFF9FBADD)
  val Unknown: Color = Color(0xFF9AA4B0)

  /** Scala cromatica EAQI (6 bande europee). */
  fun aqi(band: AqiBand): Color = when (band) {
    AqiBand.GOOD -> Positive
    AqiBand.FAIR -> Color(0xFFB6D96A)
    AqiBand.MODERATE -> Warning
    AqiBand.POOR -> AlertHigh
    AqiBand.VERY_POOR -> Danger
    AqiBand.EXTREMELY_POOR -> Extreme
  }

  /** Scala cromatica OMS per indice UV (0..11+). */
  fun uv(index: Double): Color = when {
    !index.isFinite() || index < 3.0 -> Positive
    index < 6.0 -> Warning
    index < 8.0 -> AlertHigh
    index < 11.0 -> Danger
    else -> Extreme
  }

  /** Il colore del livello di un'allerta ufficiale: giallo, arancione, rosso, gli stessi al polso e sulla cartolina. */
  fun alertLevel(level: OfficialAlertLevel): Color = Color(level.argb)

  /** Colore semantico per tipo di precipitazione nei badge del radar. */
  fun precipitationFor(kind: WeatherKind?): Color = when (kind) {
    WeatherKind.THUNDERSTORM -> Storm
    WeatherKind.SNOW, WeatherKind.HEAVY_SNOW -> Snow
    WeatherKind.HEAVY_RAIN -> RainHeavy
    WeatherKind.SLEET -> Sleet
    else -> Rain
  }
}
