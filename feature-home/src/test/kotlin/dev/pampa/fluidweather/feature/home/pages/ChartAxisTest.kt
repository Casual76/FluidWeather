package dev.pampa.fluidweather.feature.home.pages

import dev.pampa.fluidweather.strings.TimeFormats
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Sotto i grafici: tacche sulle ore tonde del posto, ed etichette che non si toccano. */
class ChartAxisTest {
  private val rome = ZoneId.of("Europe/Rome")

  private fun at(text: String, zone: ZoneId = rome) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

  /** Le ore delle tacche, sull'orologio di [zone]. */
  private fun ticks(from: String, to: String, most: Int, zone: ZoneId = rome) =
    wholeHourTicks(at(from, zone), at(to, zone), zone) { it.size <= most }.map { (at, text) ->
      // E l'etichetta dice l'ora della sua tacca; a mezzanotte, in una storia di piu' giorni, la data.
      if (!TimeFormats.isMidnight(at, zone)) assertEquals(TimeFormats.time(at, zone), text)
      Instant.ofEpochMilli(at).atZone(zone).toLocalTime().toString()
    }

  @Test
  fun `le tacche cadono sulle ore tonde, quante ne stanno`() {
    assertEquals(listOf("15:00", "16:00", "17:00", "18:00"), ticks("2026-12-22T14:10", "2026-12-22T18:50", most = 5))
    assertEquals(listOf("16:00", "18:00"), ticks("2026-12-22T14:10", "2026-12-22T18:50", most = 3))
    assertEquals(listOf("18:00", "00:00", "06:00", "12:00"), ticks("2026-12-22T14:10", "2026-12-23T14:05", most = 4))
    // Una storia di mezz'ora ha i quarti d'ora.
    assertEquals(listOf("14:15", "14:30"), ticks("2026-12-22T14:10", "2026-12-22T14:40", most = 5))
  }

  @Test
  fun `col cambio dell'ora e coi fusi di mezz'ora le tacche restano tonde`() {
    assertEquals(listOf("00:00", "04:00", "08:00", "12:00"), ticks("2026-10-24T23:20", "2026-10-25T13:00", most = 4))
    assertEquals(listOf("16:00", "20:00"), ticks("2026-12-22T14:10", "2026-12-22T22:50", most = 2, zone = ZoneId.of("Asia/Kolkata")))
  }

  @Test
  fun `una serie comincia e finisce sull'ora tonda piu' vicina`() {
    val from = at("2026-12-22T14:10")
    val series = buildRegularChartSeries((0..24).map { from + it * 3_600_000L to it.toDouble() }, maxGapMillis = 7_200_000L, zone = rome)!!
    assertEquals(at("2026-12-22T14:00"), series.timestamps.first())
    assertEquals(at("2026-12-23T14:00"), series.timestamps.last())
    assertEquals((0..24).map { it.toFloat() }, series.values)
  }

  @Test
  fun `l'engine non spinge l'ultima etichetta addosso a quella prima`() {
    // Un carattere vale 7 px, lo spazio unito 4: come col testo grande su 360 dp.
    fun width(text: String) = text.sumOf { if (it == '\u00A0') 4L else 7L }.toInt()
    for (count in 12..72) for (slot in listOf(5f, 8f, 11f, 14f, 24f)) {
      if (count * slot < 300f) continue
      val labels = spacedLabels(List(count) { "23\u00A0dic 20:00" }, slot, gap = 12f, ::width)
      // Come sceglie l'engine: il primo passo a cui ogni parola scritta sta nel suo posto.
      val stride = (1..count).firstOrNull { s -> (0 until count step s).all { i -> labels[i].split(' ').all { width(it) <= s * slot - 12f } } } ?: continue
      val places = (0 until count step stride).map { i ->
        val half = (stride * slot - 12f) / 2f
        val center = (i + 0.5f) * slot
        // Anche l'ultima resta dentro il grafico, che a destra finisce 6 px dopo l'ultima casella.
        min(max(center, half - 60f), count * slot + 6f - half)
      }
      val pushed = abs(places.last() - ((places.size - 1) * stride + 0.5f) * slot)
      if (places.size > 1) assertTrue("$count punti da $slot px: l'ultima si sposta di $pushed", pushed <= 12f)
    }
  }
}
