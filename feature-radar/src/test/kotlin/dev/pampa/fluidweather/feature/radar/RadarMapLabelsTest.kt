package dev.pampa.fluidweather.feature.radar

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import dev.pampa.fluidweather.core.weather.RainViewerPalette
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * KO 5, Tab S9: col radar scuro i nomi dei posti sopra la pioggia si confondevano col suo colore. Il contrasto si misura contro i
 * colori veri della scala, com'e' sotto le lettere: la mappa, la pioggia alla sua opacita', l'alone.
 */
class RadarMapLabelsTest {
  /** La terra e il mare dello stile `dark` di OpenFreeMap. */
  private val grounds = mapOf("terra" to Color(12, 12, 12), "mare" to Color(27, 27, 29))

  private val rain = mapOf("senza pioggia" to Color.Transparent) + RainViewerPalette.universalBlue.associate { stop ->
    val color = Color(stop.argb)
    "${stop.dbz} dBZ" to color.copy(alpha = color.alpha * RadarMapCatalog.PRECIPITATION_OPACITY)
  }

  /**
   * Quanto copre l'alone a mezzo punto dalla lettera, come lo disegna MapLibre (`symbol_sdf.fragment.glsl`): finisce a
   * [RadarMapLabels.HALO_WIDTH] e sfuma prima e dopo di quel bordo, tanto piu' largo quanto piu' e' sfocato.
   */
  private fun haloCover(): Float {
    val soft = RadarMapLabels.HALO_BLUR * 1.19f + 0.42f
    val t = ((RadarMapLabels.HALO_WIDTH - 0.5f + soft) / (2 * soft)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
  }

  private fun contrast(ink: Color, under: Color): Float {
    val (a, b) = (ink.luminance() + 0.05f) to (under.luminance() + 0.05f)
    return maxOf(a, b) / minOf(a, b)
  }

  @Test fun `i nomi si leggono sopra ogni colore della pioggia e sopra la mappa nuda`() {
    val halo = Color(RadarMapLabels.HALO).let { it.copy(alpha = it.alpha * haloCover()) }
    val ink = Color(RadarMapLabels.INK)
    val seen = grounds.flatMap { (ground, map) -> rain.map { (name, color) -> "$ground, $name" to contrast(ink, halo.compositeOver(color.compositeOver(map))) } }
    println(seen.joinToString("\n") { (name, ratio) -> "%s: %.2f".format(Locale.ROOT, name, ratio) })
    assertEquals("", seen.filter { it.second < 4.5f }.joinToString("\n"))
    // La mappa scura resta calma: chiari quanto basta, mai bianchi come le etichette dei posti salvati.
    assertTrue("${ink.luminance()}", ink.luminance() in 0.4f..0.6f)
  }

  /** Le scritte dei due stili, dal servizio (24/12/2026): si ritoccano solo i nomi dei posti e dei mari, e solo in quello scuro. */
  @Test fun `solo i nomi dei posti e dei mari, e il radar chiaro non cambia`() {
    val dark = listOf(
      "water_name", "road_oneway", "road_oneway_opposite", "highway_name_other", "highway_name_motorway", "place_other", "place_suburb",
      "place_village", "place_town", "place_city", "place_city_large", "place_state", "place_country_other", "place_country_minor", "place_country_major",
    )
    val light = listOf(
      "waterway_line_label", "water_name_point_label", "water_name_line_label", "highway-name-path", "highway-name-minor", "highway-name-major",
      "highway-shield-non-us", "highway-shield-us-interstate", "road_shield_us", "airport", "label_other", "label_village", "label_town", "label_state",
      "label_city", "label_city_capital", "label_country_3", "label_country_2", "label_country_1",
    )
    assertEquals(listOf("water_name") + dark.drop(5), dark.filter(RadarMapLabels::isName))
    assertEquals(emptyList<String>(), light.filter(RadarMapLabels::isName))
  }
}
