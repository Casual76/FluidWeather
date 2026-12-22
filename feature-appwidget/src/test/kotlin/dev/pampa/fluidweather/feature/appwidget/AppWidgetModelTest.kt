package dev.pampa.fluidweather.feature.appwidget

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.DataAge
import dev.pampa.fluidweather.core.model.DataFreshness
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.NowcastVerdictRecord
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.nowcast.verdict.AlertLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Il contenuto del widget, deciso fuori dalla composable.
 *
 * La composable Glance resta un renderer senza decisioni proprio perche' qui si possa chiedere
 * tutto a un test: sul telefono un widget si prova solo appoggiandolo e guardandolo.
 */
class AppWidgetModelTest {

  private val adesso = 1_781_517_600_000L
  private val ora = 3_600_000L

  /** L'inizio di oggi: massima e minima ci sono solo se le ore coprono tutto il giorno. */
  private val zona = java.time.ZoneId.systemDefault()
  private val mezzanotte = java.time.Instant.ofEpochMilli(adesso).atZone(zona).toLocalDate()
    .atStartOfDay(zona).toInstant().toEpochMilli()

  private fun ore(count: Int, from: Long = adesso) = (0 until count).map { h ->
    FusedHour(
      timestampMillis = from + h * ora,
      values = mapOf(FusionVariables.TEMPERATURE to FusedValue(18.0 + h, emptyList())),
      kind = WeatherKind.RAIN,
    )
  }

  private fun istantanea(fetchedAtMillis: Long = adesso, hours: List<FusedHour> = ore(8, adesso - ora)) =
    WeatherSnapshot(
      placeKey = WeatherSnapshot.GPS_KEY,
      latitude = 43.8,
      longitude = 11.2,
      fetchedAtMillis = fetchedAtMillis,
      fetches = emptyList(),
      fused = FusedForecast(hours, emptyMap()),
      context = null,
    )

  private fun verdetto(level: AlertLevel = AlertLevel.ALLERTA) = NowcastVerdictRecord(
    timestampMillis = adesso,
    probability01 = 0.2,
    probability13 = 0.7,
    probability36 = 0.4,
    level = level.name,
  )

  // ------------------------------------------------------------------------------- le taglie

  @Test
  fun `le tre taglie dichiarate cadono dove devono`() {
    assertEquals(AppWidgetTier.SMALL, tierFor(DpSize(110.dp, 110.dp)))
    assertEquals(AppWidgetTier.MEDIUM, tierFor(DpSize(250.dp, 110.dp)))
    assertEquals(AppWidgetTier.LARGE, tierFor(DpSize(250.dp, 200.dp)))
  }

  @Test
  fun `largo e basso non e' grande`() {
    // 4x1: c'e' larghezza per il verdetto ma non altezza per la striscia delle ore.
    assertEquals(AppWidgetTier.MEDIUM, tierFor(DpSize(320.dp, 70.dp)))
  }

  @Test
  fun `alto e stretto resta piccolo`() {
    // 2x4: l'altezza non basta a fare spazio, se il testo non ci sta in larghezza.
    assertEquals(AppWidgetTier.SMALL, tierFor(DpSize(110.dp, 280.dp)))
  }

  // ------------------------------------------------------------------- cosa entra nel modello

  @Test
  fun `la piccola non calcola quello che non disegnera'`() {
    val model = AppWidgetModelBuilder.of(istantanea(), null, verdetto(), adesso, AppWidgetTier.SMALL, zona)

    assertTrue("la piccola non ha spazio per le ore", model.hours.isEmpty())
    assertNull("ne' per il verdetto", model.verdictLevel)
    assertEquals(19.0, model.temperatureC!!, 0.0)
    assertTrue(model.usesHourlyForecast)
  }

  @Test
  fun `la media porta il verdetto ma non la striscia`() {
    val model = AppWidgetModelBuilder.of(istantanea(), null, verdetto(), adesso, AppWidgetTier.MEDIUM, zona)

    assertEquals(AlertLevel.ALLERTA, model.verdictLevel)
    assertEquals(70, model.verdictProbabilityPercent)
    assertEquals("1-3h", model.verdictWindow)
    assertTrue(model.hours.isEmpty())
  }

  @Test
  fun `la grande porta sei ore, tutte future`() {
    val model = AppWidgetModelBuilder.of(istantanea(), null, verdetto(), adesso, AppWidgetTier.LARGE, zona)

    assertEquals(AppWidgetModelBuilder.STRIP_HOURS, model.hours.size)
    assertTrue("un'ora passata nella striscia", model.hours.all { it.timestampMillis > adesso })
  }

  @Test
  fun `legacy cache retains temperature as explicitly qualified hourly forecast`() {
    // The legacy forecast is still useful, but the model must expose its forecast qualification.
    val model = AppWidgetModelBuilder.of(istantanea(), null, null, adesso, AppWidgetTier.MEDIUM, zona)

    assertEquals(19.0, model.temperatureC!!, 0.0)
    assertTrue(model.usesHourlyForecast)
  }

  @Test
  fun `un'istantanea di nove ore fa e' molto vecchia, ma si mostra`() {
    val vecchia = istantanea(fetchedAtMillis = adesso - 9 * ora)

    val model = AppWidgetModelBuilder.of(vecchia, null, null, adesso, AppWidgetTier.MEDIUM, zona)

    assertEquals(DataFreshness.VERY_STALE, model.freshness)
    assertEquals(19.0, model.temperatureC!!, 0.0)
    assertTrue(model.usesHourlyForecast)
    assertEquals(adesso - 9 * ora, model.dataAtMillis)
  }

  @Test
  fun `senza istantanea il widget lo dice`() {
    val model = AppWidgetModelBuilder.of(null, null, null, adesso, AppWidgetTier.LARGE, zona)

    assertTrue(model.isEmpty)
    assertEquals(DataFreshness.NONE, model.freshness)
    assertNull(model.dataAtMillis)
  }

  @Test
  fun `un livello sconosciuto non fa cadere il widget`() {
    // Lo storico salva il livello come stringa: una versione futura potrebbe scriverne uno nuovo.
    val strano = verdetto().copy(level = "TEMPESTA_DI_RANE")

    val model = AppWidgetModelBuilder.of(istantanea(), null, strano, adesso, AppWidgetTier.MEDIUM, zona)

    assertNull(model.verdictLevel)
  }

  @Test
  fun `un verdetto a probabilita' zero non dice niente`() {
    val muto = verdetto().copy(probability01 = 0.0, probability13 = 0.0, probability36 = 0.0)

    val model = AppWidgetModelBuilder.of(istantanea(), null, muto, adesso, AppWidgetTier.MEDIUM, zona)

    assertNull(model.verdictProbabilityPercent)
    assertNull(model.verdictWindow)
  }

  // ------------------------------------------------------- la riga in fondo al compatto

  @Test
  fun `le taglie compatte portano massima, minima e pioggia`() {
    // Lo spazio che restava in fondo: e' la richiesta dell'utente dopo aver visto la 1.2.0.
    listOf(AppWidgetTier.SMALL, AppWidgetTier.MEDIUM).forEach { tier ->
      val model = AppWidgetModelBuilder.of(istantanea(hours = ore(24, mezzanotte)), null, null, adesso, tier, zona)

      assertNotNull("$tier senza massima", model.maxC)
      assertNotNull("$tier senza minima", model.minC)
    }
  }

  @Test
  fun `la grande non li porta, sotto ci sono gia' le ore`() {
    val model = AppWidgetModelBuilder.of(istantanea(), null, null, adesso, AppWidgetTier.LARGE, zona)

    assertNull(model.maxC)
    assertNull(model.minC)
    assertNull(model.rainProbabilityPercent)
  }

  @Test
  fun `massima e minima sono quelle di OGGI, non delle prossime 24 ore`() {
    // Alle 23 "la massima delle prossime 24 ore" sarebbe quella di domani: un numero giusto per
    // una domanda che nessuno ha fatto. Qui domani e' molto piu' caldo e non deve entrare.
    val oggi = ore(24, mezzanotte).mapIndexed { h, hour ->
      hour.copy(values = mapOf(FusionVariables.TEMPERATURE to FusedValue(18.0 + h / 2.0, emptyList())))
    }
    val domani = (24 until 27).map { h ->
      FusedHour(
        timestampMillis = mezzanotte + h * ora,
        values = mapOf(FusionVariables.TEMPERATURE to FusedValue(40.0, emptyList())),
        kind = WeatherKind.CLEAR,
      )
    }

    val model = AppWidgetModelBuilder.of(istantanea(hours = oggi + domani), null, null, adesso, AppWidgetTier.SMALL, zona)

    assertTrue("la massima di domani e' finita in quella di oggi", model.maxC!! < 30.0)
  }

  @Test
  fun `la pioggia e' la piu' alta in vista, non la media`() {
    // Un temporale di un'ora dentro sei ore di sereno: la media lo cancellerebbe, e l'ombrello
    // resterebbe a casa.
    val hours = (0 until 6).map { h ->
      FusedHour(
        timestampMillis = adesso + h * ora,
        values = mapOf(FusionVariables.PRECIP_PROBABILITY to FusedValue(if (h == 3) 80.0 else 5.0, emptyList())),
        kind = WeatherKind.CLEAR,
      )
    }

    val model = AppWidgetModelBuilder.of(istantanea(hours = hours), null, null, adesso, AppWidgetTier.SMALL, zona)

    assertEquals(80, model.rainProbabilityPercent)
  }

  @Test
  fun `la pioggia guarda avanti, non indietro`() {
    // Un acquazzone di due ore fa non e' un motivo per prendere l'ombrello adesso.
    val hours = listOf(
      FusedHour(adesso - 2 * ora, mapOf(FusionVariables.PRECIP_PROBABILITY to FusedValue(90.0, emptyList())), null),
      FusedHour(adesso + ora, mapOf(FusionVariables.PRECIP_PROBABILITY to FusedValue(10.0, emptyList())), null),
    )

    val model = AppWidgetModelBuilder.of(istantanea(hours = hours), null, null, adesso, AppWidgetTier.SMALL, zona)

    assertEquals(10, model.rainProbabilityPercent)
  }

  @Test
  fun `senza probabilita' non si inventa uno zero`() {
    // Zero vuol dire "non pioggera'"; assente vuol dire "non lo so". Non sono la stessa cosa.
    val model = AppWidgetModelBuilder.of(istantanea(), null, null, adesso, AppWidgetTier.SMALL, zona)

    assertNull(model.rainProbabilityPercent)
  }

  // -------------------------------------------------------------------------------- le icone

  @Test
  fun `ogni tipo di tempo ha il suo disegno`() {
    // `when` esaustivo nel codice, ma un ramo puo' sempre puntare a una risorsa sbagliata.
    WeatherKind.entries.forEach {
      assertNotEquals("$it senza icona", 0, it.appWidgetIconRes())
    }
    assertNotEquals(0, null.appWidgetIconRes())
  }

  @Test
  fun `pioggia e pioggia forte condividono il disegno, non la storia`() {
    // Nove vettori per tredici tipi: a 17 dp la differenza non si vede, e la porta la tinta.
    assertEquals(WeatherKind.RAIN.appWidgetIconRes(), WeatherKind.HEAVY_RAIN.appWidgetIconRes())
    assertNotEquals(WeatherKind.RAIN.appWidgetIconRes(), WeatherKind.SNOW.appWidgetIconRes())
  }

  @Test
  fun `l'eta' del widget usa la stessa scala della home`() {
    val model = AppWidgetModelBuilder.of(istantanea(adesso - 2 * ora), null, null, adesso, AppWidgetTier.MEDIUM, zona)

    assertEquals(DataAge.of(adesso - 2 * ora, adesso), model.freshness)
  }

  @Test
  fun `di notte il sereno prende la luna, non il sole`() {
    // Il baco piu' visibile del widget: alle due di notte, con il cielo sereno, disegnava un sole
    // coi raggi. La mappa conosceva solo la condizione e non l'ora.
    val giorno = WeatherKind.CLEAR.appWidgetIconRes(DayPhase.DAY)
    val notte = WeatherKind.CLEAR.appWidgetIconRes(DayPhase.NIGHT)

    assertNotEquals("sereno di notte e sereno di giorno non sono lo stesso disegno", giorno, notte)
    assertEquals(giorno, WeatherKind.CLEAR.appWidgetIconRes(DayPhase.DUSK))
    assertNotEquals(
      WeatherKind.PARTLY_CLOUDY.appWidgetIconRes(DayPhase.DAY),
      WeatherKind.PARTLY_CLOUDY.appWidgetIconRes(DayPhase.NIGHT),
    )
  }

  @Test
  fun `sotto una coltre non cambia niente fra giorno e notte`() {
    // Nel nuvoloso, nella nebbia, nella neve il cielo non si vede: due disegni sarebbero due modi
    // di dire la stessa cosa, e uno dei due sarebbe sbagliato per meta' delle ore.
    listOf(WeatherKind.CLOUDY, WeatherKind.FOG, WeatherKind.SNOW, WeatherKind.RAIN).forEach {
      assertEquals("$it", it.appWidgetIconRes(DayPhase.DAY), it.appWidgetIconRes(DayPhase.NIGHT))
    }
  }

  private fun assertNotNull(value: Any?) = assertTrue(value != null)

  private fun assertNotNull(message: String, value: Any?) = assertTrue(message, value != null)
}
