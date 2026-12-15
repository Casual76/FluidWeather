package dev.pampa.fluidweather.wear.contract

import dev.pampa.fluidweather.core.model.*
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class WatchWeatherCodecTest {
  private val time = 1_800_000_000_000L
  private val alert = WatchAlert("Vento", WatchSeverity.SEVERE, time, time + 60_000L,
    "Marche", "Meteoalarm", "Attenzione\nalle raffiche", "  Ripararsi. ")
  private val current = WatchCurrent(15.5, 14.0, WeatherKind.CLEAR, true, 6.0, 20.0, 10.0, 50.0)
  private val location = WatchLocation(
    "Forlì", "Europe/Rome", current,
    listOf(WatchHour(time, WeatherKind.FOG, true, 15.0, 75.0)),
    listOf(WatchDay(LocalDate.of(2026, 12, 15), WeatherKind.CLOUDY, 8.0, 16.0, 35.0)),
    WatchNowcast(time, 11, 92, 0, true, time + 15_000, null),
    listOf(alert),
  )
  private val weather = WatchWeather(time + 500, time, UnitPreferences.forCountry("US"), "en-US", location)

  private fun bytes(value: WatchWeather) = WatchWeatherCodec.encode(value)
  private fun read(bytes: ByteArray) = (WatchWeatherCodec.decode(bytes) as WatchWeatherCodec.Ok).value

  @Test fun andataERitornoAncheSenzaPosizione() {
    assertEquals(weather, read(bytes(weather)))
    val absent = weather.copy(location = null, fetchedAtMillis = null)
    assertEquals(absent, read(bytes(absent)))
    assertEquals(time + 10_800_000, read(bytes(weather)).staleAfterMillis)
  }

  @Test fun ignoraCampiNuoviAncheAnnidati() {
    val json = bytes(weather).decodeToString().replace("{", """{"extra":[1,true],""")
    assertEquals(weather, read(json.encodeToByteArray()))
  }

  @Test fun leggeLaV1AncheSenzaIlProprioScrittore() {
    val json = """
      {"version":1,"generatedAtMillis":123,"language":"it-IT","locationAvailable":false,
       "units":{"temperature":"c","wind":"kmh","pressure":"hpa","precipitation":"mm","distance":"km"}}
    """.trimIndent()
    assertEquals(WatchWeather(123, null, UnitPreferences.METRIC, "it-IT", null), read(json.encodeToByteArray()))
  }

  @Test fun primaLaVersionePoiIlResto() {
    assertEquals(WatchWeatherCodec.Unsupported(42), WatchWeatherCodec.decode("""{"version":42}""".encodeToByteArray()))
  }

  @Test fun inputIlleggibileNonLancia() {
    val corrupted = bytes(weather).also { it[it.indexOf('F'.code.toByte())] = -1 }
    val invalid = listOf("", "null", "[]", "12", "{", "{}", """{"version":1}""", "[".repeat(8000))
    (invalid.map { it.encodeToByteArray() } + listOf(corrupted, ByteArray(16385))).forEach {
      assertTrue(WatchWeatherCodec.decode(it) is WatchWeatherCodec.Unreadable)
    }
  }

  @Test fun ilNumeroNonFinitoDiventaUnAssenteAncheInLettura() {
    val encoded = bytes(weather.copy(location = location.copy(current = current.copy(
      windKmh = Double.NaN, minC = Double.NEGATIVE_INFINITY, maxC = Double.POSITIVE_INFINITY))))
    val data = read(encoded.decodeToString().replace("15.5", "1e999").encodeToByteArray()).location!!.current
    assertNull(data.windKmh)
    assertNull(data.minC)
    assertNull(data.maxC)
    assertNull(data.temperatureC)
    assertEquals(current.apparentC, data.apparentC)
  }

  @Test fun improntaSoloDelContenuto() {
    assertEquals(weather.fingerprint(), weather.copy(generatedAtMillis = time + 1_000).fingerprint())
    assertNotEquals(weather.fingerprint(), weather.copy(fetchedAtMillis = time + 1).fingerprint())
    assertNotEquals(weather.fingerprint(), weather.copy(location = location.copy(name = "Pisa")).fingerprint())
  }

  @Test fun codiciUnivociCompletiEBidirezionali() {
    fun <T> checkCodes(values: List<T>, codes: WireCodes<T>) {
      val keys = values.map { codes.encode(it) }
      assertEquals(values.size, keys.distinct().size)
      assertEquals(values, keys.map { codes.decode(it) })
    }
    checkCodes(WeatherKind.entries, WatchCodes.kind)
    checkCodes(TemperatureUnit.entries, WatchCodes.temperature)
    checkCodes(WindUnit.entries, WatchCodes.wind)
    checkCodes(PressureUnit.entries, WatchCodes.pressure)
    checkCodes(PrecipitationUnit.entries, WatchCodes.precipitation)
    checkCodes(DistanceUnit.entries, WatchCodes.distance)
    checkCodes(WatchSeverity.entries, WatchCodes.severity)
    assertEquals("partly-cloudy", WatchCodes.kind.encode(WeatherKind.PARTLY_CLOUDY))
    assertEquals("f", WatchCodes.temperature.encode(TemperatureUnit.FAHRENHEIT))
  }

  @Test fun condizioneFuturaNonFaPerdereIlResto() {
    val value = read(bytes(weather).decodeToString().replace("\"clear\"", "\"future\"").encodeToByteArray())
    assertEquals(WeatherKind.UNKNOWN, value.location!!.current.kind)
    assertEquals(weather.units, value.units)
  }

  @Test fun iTettiNonTaglianoUnaCoppiaDiSurrogati() {
    fun long(limit: Int) = "a".repeat(limit - 1) + "🌧!"
    val item = alert.copy(event = long(128), area = long(160), source = long(96),
      description = long(1200), instruction = long(480))
    val result = read(bytes(weather.copy(location = location.copy(name = long(96), alerts = listOf(item)))))
    val place = result.location!!
    val first = place.alerts.single()
    assertEquals("a".repeat(95), place.name)
    assertEquals("a".repeat(127), first.event)
    assertEquals("a".repeat(159), first.area)
    assertEquals("a".repeat(95), first.source)
    assertEquals("a".repeat(1199), first.description)
    assertEquals("a".repeat(479), first.instruction)
  }

  @Test fun primaSiAccorcianoLeDescrizioni() {
    val full = alert.copy(description = "雨".repeat(6000), instruction = "i".repeat(350))
    val result = read(bytes(weather.copy(location = location.copy(alerts = List(5) { full }))))
    result.location!!.alerts.forEach {
      assertEquals(full.instruction, it.instruction)
      assertTrue(it.description!!.length < 1200)
    }
  }

  @Test fun casoPeggioreAncheConEscapeJsonEUtf8() {
    for (text in listOf("⚠🌧".repeat(5000), "\u0001".repeat(10_000))) {
      val long = WatchAlert(text, WatchSeverity.EXTREME, Long.MIN_VALUE, Long.MAX_VALUE, text, text, text, text)
      val n = -Double.MAX_VALUE
      val full = location.copy(
        name = text,
        current = WatchCurrent(n, n, WeatherKind.PARTLY_CLOUDY, false, n, n, n, n),
        hours = List(30) { WatchHour(Long.MIN_VALUE, WeatherKind.PARTLY_CLOUDY, false, n, n) },
        days = List(10) { WatchDay(LocalDate.MIN, WeatherKind.PARTLY_CLOUDY, n, n, n) },
        alerts = List(8) { long },
      )
      val original = weather.copy(location = full)
      val encoded = bytes(original)
      assertEquals(original.fingerprint(), read(encoded).fingerprint())
      println("Caso peggiore (${text.first().code}): ${encoded.size} byte")
      assertTrue(encoded.size <= 16 * 1024)
      val decoded = read(encoded).location!!
      assertEquals(15, decoded.hours.size)
      assertEquals(7, decoded.days.size)
      assertEquals(5, decoded.alerts.size)
      decoded.alerts.forEach { a ->
        listOfNotNull(a.event, a.source, a.area, a.description, a.instruction).forEach {
          assertTrue(text.startsWith(it))
          assertFalse(it.lastOrNull()?.isHighSurrogate() == true)
        }
        assertTrue(a.source.isNotEmpty() && a.event.isNotEmpty())
        assertFalse(a.description.isNullOrEmpty())
        assertFalse(a.instruction.isNullOrEmpty())
      }
    }
  }

  @Test fun complicazioniConUnitaIconaScadenzaEAnello() {
    val specs = weather.complications()
    assertEquals(listOf("meteo-adesso", "meteo-pioggia", "meteo-allerta"), specs.map { it.key })
    assertEquals(UnitMath.temperature(15.5, TemperatureUnit.FAHRENHEIT), specs[0].number)
    assertEquals("clear-night", specs[0].iconCode)
    assertEquals(92.0, specs[1].number)
    assertEquals(0.92f, specs[1].progress)
    assertEquals("severe", specs[2].code)
    assertEquals(alert.expiresMillis, specs[2].staleAfterMillis)
    assertEquals(weather.staleAfterMillis, specs[0].staleAfterMillis)
  }

  @Test fun limiteDellAnelloEScadenzaDelVerdettoPrimaDelMeteo() {
    val rain = WatchNowcast(time - 500, 101, null, null, false, null, null)
    val spec = weather.copy(location = location.copy(nowcast = rain)).complications()[1]
    assertEquals(1f, spec.progress)
    assertEquals(100.0, spec.number)
    assertEquals(rain.atMillis + WatchWeather.MAX_AGE_MILLIS, spec.staleAfterMillis)
  }

  @Test fun nessunaAllertaEDatoAssenteSonoDiversi() {
    val specs = weather.copy(location = location.copy(alerts = emptyList(), nowcast = null)).complications()
    assertEquals("none", specs.last().code)
    assertNull(specs[1].progress)
    assertTrue(weather.copy(location = null).complications().all { it.code == "unavailable" })
  }
}
