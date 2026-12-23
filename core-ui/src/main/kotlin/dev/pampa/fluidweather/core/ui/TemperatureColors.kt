package dev.pampa.fluidweather.core.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

/**
 * Il colore di una temperatura: una scala sola per tutta l'app, e assoluta. 22° hanno lo stesso colore d'estate e d'inverno,
 * nella striscia, nelle pagine, nei widget; da zero in su sono le tinte della mappa della temperatura del radar, che arrivano
 * gia' dipinte dal servizio. Niente azzurro: e' della pioggia. Chi confonde i colori ha la chiarezza, che cambia da un
 * gradino all'altro, e il numero, che c'e' sempre.
 *
 * Per cambiare scala basta cambiare [stops].
 */
object TemperatureColors {
  /** Gradi Celsius e colore, dal freddo al caldo. Viola il gelo, ghiaccio a zero, poi verde, giallo, arancio e rosso. */
  private val stops = listOf(
    -30.0 to 0xFFC991F2, -15.0 to 0xFFB39AF8, -6.0 to 0xFFBDB5F7, -2.0 to 0xFFD3DCEA, 2.0 to 0xFF7ADFC6,
    10.0 to 0xFFA5D65E, 20.0 to 0xFFFBE36A, 25.0 to 0xFFFBB84C, 30.0 to 0xFFF98A3C, 38.0 to 0xFFFF6C52,
  ).map { (celsius, argb) -> celsius to Color(argb) }

  /**
   * Il filo scuro attorno a una barra o a una linea coi colori della scala: i gradi estremi sono chiari quanto il vetro col
   * sole o la neve dietro, in fondo allo schermo, e senza non arriverebbero a 3:1. Nel widget e' `widget_bar_rim`.
   */
  val Rim = Color.Black.copy(alpha = 0.4f)
  val RimWidth = 1.dp

  fun at(celsius: Double): Color {
    val after = stops.indexOfFirst { it.first >= celsius }
    if (after <= 0) return if (after == 0) stops.first().second else stops.last().second
    val (from, cold) = stops[after - 1]
    val (to, warm) = stops[after]
    return lerp(cold, warm, ((celsius - from) / (to - from)).toFloat())
  }

  /** La scala da [min] a [max] gradi, per una sfumatura: i due estremi e i colori della scala che ci cadono in mezzo. */
  fun between(min: Double, max: Double): Array<Pair<Float, Color>> {
    val inside = stops.filter { it.first > min && it.first < max }.map { ((it.first - min) / (max - min)).toFloat() to it.second }
    return (listOf(0f to at(min)) + inside + (1f to at(max))).toTypedArray()
  }
}
