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
    WatchNowcast(time, 11, 92, 0, true, time + 15_000, time + 30_000),
    listOf(alert), WatchAlertsStatus.OK, time, time + 1_800_000L,
  )
  private val weather = WatchWeather(time + 500, time, UnitPreferences.forCountry("US"), "en-US", location, time + 10_800_000)

  private fun bytes(value: WatchWeather) = WatchWeatherCodec.encode(value)
  private fun read(bytes: ByteArray) = (WatchWeatherCodec.decode(bytes) as WatchWeatherCodec.Ok).value

  @Test fun dateRipetuteConservanoIlPrimoGiornoAncheInLettura() {
    val first = location.days.single()
    val tomorrow = first.copy(date = first.date.plusDays(1))
    val repeated = listOf(first, first.copy(minC = -42.0), tomorrow)
    assertEquals(listOf(first, tomorrow), weather.copy(location = location.copy(days = repeated)).limited().location!!.days)
    val raw = bytes(weather.copy(location = location.copy(days = listOf(first, tomorrow)))).decodeToString()
      .replace(tomorrow.date.toString(), first.date.toString())
    assertEquals(listOf(first), read(raw.encodeToByteArray()).location!!.days)
  }

  @Test fun andataERitornoAncheSenzaPosizione() {
    assertEquals(weather, read(bytes(weather)))
    val absent = weather.copy(location = null, fetchedAtMillis = null, staleAfterMillis = null)
    assertEquals(absent, read(bytes(absent)))
    assertEquals(time + 10_800_000, read(bytes(weather)).staleAfterMillis)
  }

  /** Un campo in più nella stessa versione: chi non lo conosce legge lo stesso meteo, chi non lo riceve vale «no». */
  @Test fun laPosizioneMancataNonRompeLeVersioniMiste() {
    val missed = weather.copy(positionMissed = true)
    assertEquals(missed, read(bytes(missed)))
    val old = bytes(missed).decodeToString().replace(""","positionMissed":true""", "")
    assertEquals(bytes(weather).decodeToString(), old)
    assertFalse(read(bytes(weather)).positionMissed)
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
    assertEquals(WatchWeather(123, null, UnitPreferences.METRIC, "it-IT", null, null), read(json.encodeToByteArray()))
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
    val data = read(encoded.decodeToString().replace("15.5", "1e999").encodeToByteArray()).location!!.current!!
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
    assertEquals(WeatherKind.UNKNOWN, value.location!!.current!!.kind)
    assertEquals(weather.units, value.units)
  }

  @Test fun iTettiNonTaglianoUnaCoppiaDiSurrogati() {
    fun long(limit: Int) = "a".repeat(limit - 1) + "🌧!"
    val item = alert.copy(event = long(128), area = long(160), source = long(96),
      description = long(1200), instruction = long(480))
    val result = read(bytes(weather.copy(location = location.copy(name = long(96), alerts = listOf(item)))))
    val place = result.location!!
    val first = place.alerts.single()
    assertEquals("a".repeat(95) + "…", place.name)
    assertEquals("a".repeat(127) + "…", first.event)
    assertEquals("a".repeat(159) + "…", first.area)
    assertEquals("a".repeat(95) + "…", first.source)
    assertEquals("a".repeat(1199) + "…", first.description)
    assertEquals("a".repeat(479) + "…", first.instruction)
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
        hours = List(30) { WatchHour(Long.MIN_VALUE + it, WeatherKind.PARTLY_CLOUDY, false, n, n) },
        days = List(10) { WatchDay(LocalDate.MIN.plusDays(it.toLong()), WeatherKind.PARTLY_CLOUDY, n, n, n) },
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
          assertTrue(it.endsWith("…"))
          assertTrue(text.startsWith(it.dropLast(1)))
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
    assertEquals(rain.atMillis + 3_600_000L, spec.staleAfterMillis)
  }

  @Test fun nessunaAllertaEDatoAssenteSonoDiversi() {
    val specs = weather.copy(location = location.copy(alerts = emptyList(), nowcast = null)).complications()
    assertEquals("none", specs.last().code)
    assertNull(specs[1].progress)
    assertTrue(weather.copy(location = null).complications().all { it.code == "unavailable" })
  }

  @Test fun riferimentoV1LettoERiscrittoBytePerByte() {
    val golden = javaClass.getResource("/watch-weather-v1.json")!!.readBytes()
    assertEquals(weather.copy(staleAfterMillis = time + 5_400_000), read(golden))
    assertArrayEquals(golden, bytes(read(golden)))
  }

  @Test fun v1SenzaScadenzaDelControlloNonConfermaAllerte() {
    val json = javaClass.getResource("/watch-weather-v1.json")!!.readText()
      .replace(""""alertsValidUntilMillis":1800001800000,""", "")
    val result = read(json.encodeToByteArray())
    assertEquals(WatchAlertsStatus.UNAVAILABLE, result.location!!.alertsStatus)
    assertTrue(result.location!!.alerts.isEmpty())
    assertEquals("unavailable", result.complications().last().code)
    assertEquals(current, result.location!!.current)
  }

  @Test fun laVersionePrecedeIlTettoDellaV1() {
    fun large(version: Int, n: Int) = """{"version":$version,"x":"${"a".repeat(n)}"}""".encodeToByteArray()
    assertEquals(WatchWeatherCodec.Unsupported(2), WatchWeatherCodec.decode(large(2, 20_000)))
    assertTrue(WatchWeatherCodec.decode(large(2, 65_536)) is WatchWeatherCodec.Unreadable)
    assertTrue(WatchWeatherCodec.decode(bytes(weather) + " ".repeat(16384).encodeToByteArray()) is WatchWeatherCodec.Unreadable)
  }

  @Test fun laScadenzaLaDecideIlTelefono() {
    val early = weather.copy(staleAfterMillis = time + 12_345)
    assertEquals(early, read(bytes(early)))
    assertNotEquals(weather.fingerprint(), early.fingerprint())
    assertThrows(IllegalArgumentException::class.java) { weather.copy(staleAfterMillis = time - 1) }
    assertThrows(IllegalArgumentException::class.java) { weather.copy(fetchedAtMillis = null) }
    assertThrows(IllegalArgumentException::class.java) { weather.copy(staleAfterMillis = null) }
    assertThrows(IllegalArgumentException::class.java) { weather.copy(fetchedAtMillis = null, staleAfterMillis = null) }
    val invalid = bytes(early).decodeToString().replace((time + 12_345).toString(), (time - 1).toString())
    assertTrue(WatchWeatherCodec.decode(invalid.encodeToByteArray()) is WatchWeatherCodec.Unreadable)
  }

  @Test fun soloLeUnitaSconosciuteTornanoMetriche() {
    val json = bytes(weather).decodeToString().replace("\"mph\"", "\"breeze\"").replace("\"in\"", "\"rain\"")
    assertEquals(weather.units.copy(wind = WindUnit.KMH, precipitation = PrecipitationUnit.MM),
      read(json.encodeToByteArray()).units)
  }

  @Test fun soloUnControlloRecenteAutorizzaNessunaAllerta() {
    val place = location.copy(alerts = emptyList())
    val codes = mapOf(WatchAlertsStatus.OK to "ok", WatchAlertsStatus.UNAVAILABLE to "unavailable",
      WatchAlertsStatus.NOT_COVERED to "not-covered", WatchAlertsStatus.OFF to "off")
    for (status in WatchAlertsStatus.entries) {
      val value = weather.copy(location = place.copy(alertsStatus = status))
      assertTrue(bytes(value).decodeToString().contains("\"alertsStatus\":\"${codes.getValue(status)}\""))
      val decoded = read(bytes(value))
      assertEquals(status, decoded.location!!.alertsStatus)
      assertEquals(if (status == WatchAlertsStatus.OK) "none" else codes.getValue(status), decoded.complications().last().code)
    }
    for (checked in listOf(null, time + 600)) {
      val value = weather.copy(location = place.copy(alertsCheckedAtMillis = checked))
      assertEquals("unavailable", value.complications().last().code)
    }
    val json = bytes(weather).decodeToString()
    val unknown = read(json.replace("\"ok\"", "\"future\"").encodeToByteArray())
    assertEquals(WatchAlertsStatus.UNAVAILABLE, unknown.location!!.alertsStatus)
    assertEquals("unavailable", unknown.complications().last().code)
    val missing = json.replace("\"alertsStatus\":\"ok\",", "")
    assertTrue(WatchWeatherCodec.decode(missing.encodeToByteArray()) is WatchWeatherCodec.Unreadable)
  }

  @Test fun scadenzeEspliciteDelControlloEDellaTestata() {
    val place = location.copy(alerts = emptyList(), alertsValidUntilMillis = time + 2_400_000,
      current = current.copy(staleAfterMillis = time + 12_345))
    val value = read(bytes(weather.copy(location = place)))
    assertEquals(place, value.location)
    assertEquals(time + 12_345, value.complications().first().staleAfterMillis)
    assertEquals("none", value.complications(time + 2_399_999).last().code)
    assertEquals("unavailable", value.complications(time + 2_400_000).last().code)
    assertEquals("unavailable", weather.copy(location = place.copy(alertsValidUntilMillis = null)).complications().last().code)
  }

  @Test fun tempiEstremiLinguaEFusoAlLimite() {
    val min = Long.MIN_VALUE
    val text = "\u0001".repeat(6000)
    val a = WatchAlert(text, WatchSeverity.EXTREME, min, min, text, text, text, text)
    val n = -Double.MAX_VALUE
    val place = location.copy(
      name = text, zoneId = text.take(64), alerts = List(5) { a },
      alertsCheckedAtMillis = min, alertsValidUntilMillis = min + 1,
      current = WatchCurrent(n, n, WeatherKind.PARTLY_CLOUDY, false, n, n, n, n, min),
      hours = List(15) { WatchHour(min + it, WeatherKind.PARTLY_CLOUDY, false, n, n) },
      days = List(7) { WatchDay(LocalDate.MIN.plusDays(it.toLong()), WeatherKind.PARTLY_CLOUDY, n, n, n) },
      nowcast = WatchNowcast(min, 100, 100, 100, false, min, min),
    )
    val value = WatchWeather(min, min, weather.units, text.take(64), place, min)
    val encoded = bytes(value)
    assertTrue(encoded.size <= WatchWeatherCodec.MAX_BYTES)
    assertEquals(value.fingerprint(), read(encoded).fingerprint())
    assertEquals(min, read(encoded).generatedAtMillis)
    val decoded = read(encoded).location!!
    assertEquals(64, decoded.zoneId.length)
    if (decoded.alerts.isEmpty()) assertEquals(WatchAlertsStatus.UNAVAILABLE, decoded.alertsStatus)
    println("Lingua e fuso estremi: ${encoded.size} byte")
  }

  @Test fun senzaTemperaturaNeCondizioneIlMeteoNonCe() {
    val place = location.copy(current = current.copy(temperatureC = Double.NaN, kind = null),
      hours = listOf(location.hours.single().copy(temperatureC = null)))
    val decoded = read(bytes(weather.copy(location = place))).location!!
    assertFalse(decoded.weatherAvailable)
    assertNull(decoded.current)
    assertTrue(decoded.hours.isEmpty())
  }

  @Test fun seiAvvisiTroncatiNonPossonoConfermareNessunaAllerta() {
    val future = List(WatchWeather.MAX_ALERTS) {
      alert.copy(event = "Vento $it", onsetMillis = time + 60_000, expiresMillis = time + 120_000)
    }
    val sixth = alert.copy(event = "Gelo", severity = WatchSeverity.MINOR, expiresMillis = null)
    val decoded = read(bytes(weather.copy(location = location.copy(alerts = future + sixth))))
    assertEquals(future, decoded.location!!.alerts)
    val before = decoded.complications(time).last()
    assertEquals("unavailable", before.code)
    assertEquals("alert-unavailable", before.iconCode)
    assertEquals(time + 60_000, before.staleAfterMillis)
    assertEquals("severe", decoded.complications(time + 60_000).last().code)
    assertEquals("unavailable", decoded.complications(time + 120_000).last().code)
    assertEquals("none", weather.copy(location = location.copy(alerts = future.dropLast(1))).complications(time).last().code)
  }

  @Test fun inVigoreSoloFraInizioEFineEScadenzaAlProssimoCambio() {
    val future = alert.copy(severity = WatchSeverity.EXTREME, onsetMillis = time + 2000, expiresMillis = time + 3000)
    val open = alert.copy(onsetMillis = null, expiresMillis = null)
    val value = weather.copy(location = location.copy(alerts = listOf(future, open)))
    assertEquals("severe", value.complications().last().code)
    assertEquals(time + 2000, value.complications().last().staleAfterMillis)
    assertEquals("extreme", value.complications(time + 2000).last().code)
    assertEquals(time + 3000, value.complications(time + 2000).last().staleAfterMillis)
    assertEquals("severe", value.complications(time + 3000).last().code)
    assertEquals(time + 1_800_000, value.complications(time + 3000).last().staleAfterMillis)
    val later = weather.copy(location = location.copy(alerts = listOf(future)))
    assertEquals("none", later.complications().last().code)
    assertEquals(time + 2000, later.complications().last().staleAfterMillis)
    assertEquals("unavailable", later.complications(time + 1_800_000).last().code)
    assertEquals("unavailable", later.complications(time + 3_600_000)[1].code)
  }

  @Test fun riordinaLeAllerteELeOreInLetturaERifiutaEventiVuoti() {
    val json = bytes(weather).decodeToString()
    val h = json.substringAfter("\"hours\":[").substringBefore("]")
    val a = json.substringAfter("\"alerts\":[").substringBefore("]")
    val altered = json.replace(h, """${h.replace("$time", "${time + 10}")},$h,$h""")
      .replace(a, """$a,${a.replace("severe", "extreme")}""")
    val place = read(altered.encodeToByteArray()).location!!
    assertEquals(listOf(time, time + 10), place.hours.map { it.timestampMillis })
    assertEquals(WatchSeverity.EXTREME, place.alerts.first().severity)
    assertTrue(WatchWeatherCodec.decode(json.replace("Vento", " ").encodeToByteArray()) is WatchWeatherCodec.Unreadable)
  }

  @Test fun taglioPerGrafemiConPrioritaAllaPrimaAllerta() {
    val item = alert.copy(event = "a".repeat(126) + "e\u0301vio", description = "雨".repeat(3000))
    val place = read(bytes(weather.copy(location = location.copy(alerts = List(5) { item })))).location!!
    assertEquals("a".repeat(126) + "…", place.alerts.first().event)
    assertTrue(place.alerts.first().description!!.length > place.alerts.last().description!!.length)
  }
}
