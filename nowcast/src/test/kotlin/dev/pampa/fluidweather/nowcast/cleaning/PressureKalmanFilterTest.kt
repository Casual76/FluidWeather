package dev.pampa.fluidweather.nowcast.cleaning

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PressureKalmanFilterTest {

  private val filter = PressureKalmanFilter()
  private val start = 1_700_000_000_000L

  /** Rumore deterministico: uno zigzag di ±0,03 hPa, l'ampiezza tipica del sensore. */
  private fun zigzag(index: Int): Double = if (index % 2 == 0) 0.03 else -0.03

  private fun measurement(minutes: Int, hPa: Double) =
    Measurement(start + minutes * 60_000L, hPa, 0.0)

  @Test
  fun `pressione costante - tendenza a zero e incertezza sotto il rumore`() {
    val series = (0..24).map { i -> measurement(i * 15, 1013.0 + zigzag(i)) }
    val last = filter.filter(series).last()

    assertEquals(0.0, last.trendHpaPerHour, 0.1)
    assertEquals(1013.0, last.levelHpa, 0.05)
    assertTrue(last.levelSigmaHpa < 0.05)
  }

  @Test
  fun `rampa di meno un hPa l'ora - la tendenza converge sul valore vero`() {
    val series = (0..18).map { i ->
      val hours = i * 10 / 60.0
      measurement(i * 10, 1013.0 - hours + zigzag(i))
    }
    val last = filter.filter(series).last()

    assertEquals(-1.0, last.trendHpaPerHour, 0.25)
  }

  @Test
  fun `dopo un buco lungo il filtro sa di non sapere`() {
    val dense = (0..8).map { i -> measurement(i * 15, 1013.0 + zigzag(i)) }
    val beforeGap = filter.filter(dense).last()

    val withGap = dense + measurement(8 * 15 + 6 * 60, 1013.0)
    val afterGap = filter.filter(withGap).last()

    assertTrue(afterGap.trendSigmaHpaPerHour > beforeGap.trendSigmaHpaPerHour)
  }

  @Test
  fun `un punto rumoroso pesa meno di uno pulito`() {
    // Stessa serie, stesso scostamento finale — dentro al cancello, cosi' si misura il peso e
    // non il cancello: una volta dichiarato rumoroso, una volta pulito.
    val base = (0..8).map { i -> measurement(i * 15, 1013.0) }
    val outlierAt = start + 9 * 15 * 60_000L
    val trusted = filter.filter(base + Measurement(outlierAt, 1013.4, 0.0)).last()
    val distrusted = filter.filter(base + Measurement(outlierAt, 1013.4, 0.5)).last()

    assertTrue(abs(distrusted.levelHpa - 1013.0) < abs(trusted.levelHpa - 1013.0))
  }

  @Test
  fun `un punto isolato fuori dal cancello non sposta il livello`() {
    val base = (0..8).map { i -> measurement(i * 15, 1013.0 + zigzag(i)) }
    val spike = measurement(9 * 15, 1014.5)
    val back = measurement(10 * 15, 1013.0)

    val output = filter.filter(base + spike + back)

    // Il picco e' entrato nella serie ma non nello stato: il livello resta dov'era.
    assertTrue(output[9].gated)
    assertEquals(1013.0, output[9].levelHpa, 0.1)
    assertEquals(1013.0, output.last().levelHpa, 0.1)
    assertTrue(abs(output.last().trendHpaPerHour) < 0.3)
  }

  @Test
  fun `due punti che insistono sono il mondo che cambia, non rumore`() {
    val base = (0..8).map { i -> measurement(i * 15, 1013.0 + zigzag(i)) }
    // Un gradino vero: da qui in avanti la serie vive un hPa e mezzo piu' in basso.
    val after = (9..12).map { i -> measurement(i * 15, 1011.5 + zigzag(i)) }

    val output = filter.filter(base + after)

    assertTrue(output[9].gated)
    // Il decimo punto insiste: il cancello si apre e il filtro ci salta sopra.
    assertEquals(1011.5, output.last().levelHpa, 0.2)
  }

  @Test
  fun `un gradino annunciato non diventa una tendenza`() {
    val base = (0..8).map { i -> measurement(i * 15, 1013.0 + zigzag(i)) }
    val stepped = (9..14).map { i ->
      Measurement(start + i * 15 * 60_000L, 1010.0 + zigzag(i), 0.0, levelStep = i == 9)
    }

    val last = filter.filter(base + stepped).last()

    assertEquals(1010.0, last.levelHpa, 0.2)
    // Tre hPa di gradino su un quarto d'ora sarebbero -12 hPa/h letti come tendenza.
    assertTrue("tendenza dopo il gradino: ${last.trendHpaPerHour}", abs(last.trendHpaPerHour) < 1.0)
  }

  @Test
  fun `in un posto di cui non si sa la quota il livello riparte da dov'era`() {
    val base = (0..8).map { i -> measurement(i * 15, 1013.0 - i * 0.25) }
    // Tre ore di viaggio e ottocento metri di salita: novanta hPa che non sono tempo.
    val mountain = (9..14).map { i ->
      Measurement(start + (i * 15 + 180) * 60_000L, 920.0 - i * 0.25, 0.0, levelStep = i == 9, datum = Datum(1, slackHpa = Double.POSITIVE_INFINITY))
    }
    val output = filter.filter(base + mountain)
    assertTrue("${output.map { it.trendHpaPerHour }}", output.drop(4).all { abs(it.trendHpaPerHour + 1.0) < 0.3 })
    assertEquals("la differenza col passato e' quella della tendenza", 5 * 0.25, output[9].levelHpa - output.last().levelHpa, 0.2)
    assertEquals("un'ora in piu' alla stessa tendenza", output[8].levelHpa - 3.25, output[9].levelHpa, 0.4)
    assertEquals("la storia non si riscrive", 1013.0, output.first().levelHpa, 0.0)

    // Tornando si ritrova il righello di prima: quel che manca e' il tempo che e' passato.
    val back = (15..20).map { i -> measurement(i * 15 + 360, 1003.0) }
    assertEquals(1003.0, filter.filter(base + mountain + back).last().levelHpa, 0.2)
    // Se e' ignoto il primo posto, il livello e' quello misurato dopo, per tutta la serie.
    val later = filter.filter(mountain + back)
    assertEquals(1003.0, later.last().levelHpa, 0.2)
    assertEquals("quattro ore e mezza prima, a un hPa l'ora", 1007.5, later.first().levelHpa, 0.3)
  }

  @Test
  fun `di un dislivello noto solo l'errore e' quota, il resto e' tempo`() {
    val base = (0..8).map { i -> measurement(i * 15, 1013.0) }
    fun after(value: Double) = filter.filter(base + (9..14).map { i ->
      Measurement(start + (i * 15 + 45) * 60_000L, value, 0.0, levelStep = i == 9, datum = Datum(1, slackHpa = 1.2))
    }).last().levelHpa
    assertEquals("dieci metri di errore non sono un calo", 1013.0, after(1012.0), 0.1)
    assertEquals("cinque hPa si'", 1013.0 - 3.8, after(1008.0), 0.2)
  }

  @Test
  fun `misure allo stesso istante non producono passi degeneri`() {
    val series = listOf(
      measurement(0, 1013.0),
      measurement(0, 1013.1),
      measurement(15, 1013.0),
    )
    val output = filter.filter(series)
    assertTrue(output.all { it.levelSigmaHpa.isFinite() && it.trendSigmaHpaPerHour.isFinite() })
  }

  @Test
  fun `serie vuota, uscita vuota`() {
    assertTrue(filter.filter(emptyList()).isEmpty())
  }
}
