package dev.pampa.fluidweather.core.ai.tools

import dev.antigravity.fluidengine.ai.tools.ToolExecution
import dev.antigravity.fluidengine.ai.tools.ToolOutcome
import dev.pampa.fluidweather.core.ai.data.ResolvedPlace
import dev.pampa.fluidweather.core.ai.data.WeatherPlaceResolver
import dev.pampa.fluidweather.core.model.DaySummary
import dev.pampa.fluidweather.core.model.FusedForecast
import dev.pampa.fluidweather.core.model.FusedHour
import dev.pampa.fluidweather.core.model.FusedValue
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.Observation
import dev.pampa.fluidweather.core.model.ObservedCondition
import dev.pampa.fluidweather.core.model.OfficialAlert
import dev.pampa.fluidweather.core.model.OfficialAlertSource
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeatherToolCardsTest {

  private val zone = ZoneId.of("Europe/Rome")
  private val noon = Instant.parse("2026-12-08T11:00:00Z").toEpochMilli() // 12:00 CET
  private val rome = ResolvedPlace("Roma", "Lazio", 41.9028, 12.4964, "place-1", 1L, true, true, false, zoneId = "Europe/Rome")

  private fun fusedHour(offsetHours: Int, tempC: Double, kind: WeatherKind, rainProb: Double = 20.0, precipMm: Double = 0.0): FusedHour =
    FusedHour(
      timestampMillis = noon + offsetHours * 3_600_000L,
      values = mapOf(
        FusionVariables.TEMPERATURE to FusedValue(tempC, emptyList()),
        FusionVariables.PRECIP_PROBABILITY to FusedValue(rainProb, emptyList()),
        FusionVariables.PRECIPITATION to FusedValue(precipMm, emptyList()),
      ),
      kind = kind,
    )

  private fun sampleHours(days: Int = 5): List<FusedHour> =
    (0 until days * 24).map { h ->
      val dayIdx = h / 24
      val hourOfDay = h % 24
      val kind = if (dayIdx % 2 == 0) WeatherKind.PARTLY_CLOUDY else WeatherKind.RAIN
      val temp = 10.0 + (hourOfDay % 12) * 0.7 + dayIdx * 0.5
      val rainProb = if (kind == WeatherKind.RAIN) 75.0 else 15.0
      val precipMm = if (kind == WeatherKind.RAIN && hourOfDay in 12..15) 1.8 else 0.0
      fusedHour(h, temp, kind, rainProb, precipMm)
    }

  private fun fakeContext(
    locale: Locale = Locale.ITALIAN,
    actions: ActionSink = object : ActionSink {
      override suspend fun perform(action: AssistantAction): ActionOutcome = ActionOutcome.DONE
    },
  ): ToolContext = ToolContext(
    sourcesProvider = { error("Unexpected sources access") },
    unitsProvider = { error("Unexpected units access") },
    resourcesProvider = { error("Unexpected resources access") },
    locale = locale,
    zone = zone,
    nowMillis = noon,
    selected = rome,
    actionsEnabled = true,
    actions = actions,
  )

  private fun fakeResolver(hours: List<FusedHour> = sampleHours(), foundPlaces: List<Place> = emptyList()): WeatherPlaceResolver {
    val snap = WeatherSnapshot(
      placeKey = rome.snapshotKey,
      latitude = rome.latitude,
      longitude = rome.longitude,
      fetchedAtMillis = noon,
      fetches = emptyList(),
      fused = FusedForecast(hours, mapOf("open-meteo" to 1.0)),
      context = null,
      zoneId = "Europe/Rome",
    )
    return object : WeatherPlaceResolver {
      override suspend fun resolve(query: String?, selected: ResolvedPlace?) = rome
      override suspend fun search(query: String, limit: Int) = foundPlaces.take(limit)
      override suspend fun snapshot(place: ResolvedPlace, maxAgeMillis: Long) = snap
    }
  }

  @Test
  fun `all 6 WeatherToolCards builders emit valid v1 cards with open null`() {
    val nowCard = WeatherToolCards.weatherNow(
      place = "Roma",
      condition = "Parzialmente nuvoloso",
      kind = WeatherKind.PARTLY_CLOUDY,
      temperatureC = 14.36,
      observedAtMillis = noon,
      zone = zone,
      feelsLikeC = 13.8,
      rainProbabilityPercent = 25.0,
    )
    assertNotNull(nowCard)
    assertEquals("weather", nowCard!!.domain)
    assertEquals("now", nowCard.view)
    assertEquals(1, nowCard.version)
    assertNull(nowCard.open)
    assertTrue(nowCard.validate())
    assertEquals(14.4, nowCard.fields["temperatureC"]!!.jsonPrimitive.double, 0.001)

    val hoursCard = WeatherToolCards.weatherHours("Roma", sampleHours(1).take(12), zone)
    assertNotNull(hoursCard)
    assertEquals("weather", hoursCard!!.domain)
    assertEquals("hours", hoursCard.view)
    assertNull(hoursCard.open)
    assertTrue(hoursCard.validate())
    assertEquals(12, (hoursCard.fields["hours"] as JsonArray).size)

    val dayCard = WeatherToolCards.weatherDay(
      place = "Roma",
      date = LocalDate.of(2026, 12, 9),
      condition = "Pioggia",
      kind = WeatherKind.RAIN,
      minC = 8.2,
      maxC = 14.9,
      rainProbabilityPercent = 80.0,
    )
    assertNotNull(dayCard)
    assertEquals("weather", dayCard!!.domain)
    assertEquals("day", dayCard.view)
    assertNull(dayCard.open)
    assertTrue(dayCard.validate())

    val weekDays = listOf(
      DaySummary(LocalDate.of(2026, 12, 8), WeatherKind.CLEAR, 7.0, 15.0, 10.0, 0.0, 12.0, 18.0, null, null, emptyList()),
      DaySummary(LocalDate.of(2026, 12, 9), WeatherKind.RAIN, 8.0, 13.0, 80.0, 6.2, 24.0, 35.0, null, null, emptyList()),
      DaySummary(LocalDate.of(2026, 12, 10), WeatherKind.CLOUDY, 6.0, 14.0, 30.0, 0.4, 15.0, 22.0, null, null, emptyList()),
    )
    val weekCard = WeatherToolCards.weatherWeek("Roma", weekDays) { it?.name ?: "Sereno" }
    assertNotNull(weekCard)
    assertEquals("weather", weekCard!!.domain)
    assertEquals("week", weekCard.view)
    assertNull(weekCard.open)
    assertTrue(weekCard.validate())
    assertEquals(3, (weekCard.fields["days"] as JsonArray).size)

    val alerts = listOf(
      OfficialAlert(
        id = "a1",
        source = OfficialAlertSource.METEOALARM,
        event = "Temporali",
        severity = "Moderate",
        headline = null,
        description = null,
        instruction = null,
        areaDescription = "Lazio",
        sender = "DPC",
        onsetMillis = noon,
        expiresMillis = noon + 6 * 3_600_000L,
        link = null,
      ),
      OfficialAlert(
        id = "a2",
        source = OfficialAlertSource.METEOALARM,
        event = "Vento forte",
        severity = "Red",
        headline = null,
        description = null,
        instruction = null,
        areaDescription = "Roma",
        sender = "DPC",
        onsetMillis = noon,
        expiresMillis = noon + 8 * 3_600_000L,
        link = null,
      ),
    )
    val alertCard = WeatherToolCards.weatherAlert("Roma", alerts, zone)
    assertNotNull(alertCard)
    assertEquals("weather", alertCard!!.domain)
    assertEquals("alert", alertCard.view)
    assertNull(alertCard.open)
    assertTrue(alertCard.validate())
    assertEquals("extreme", (alertCard.fields["severity"] as JsonPrimitive).content)
    assertEquals("Vento forte", (alertCard.fields["event"] as JsonPrimitive).content)

    val placeCard = WeatherToolCards.placesPlace("Roma", 41.9028, 12.4964, "Lazio")
    assertNotNull(placeCard)
    assertEquals("places", placeCard!!.domain)
    assertEquals("place", placeCard.view)
    assertNull(placeCard.open)
    assertTrue(placeCard.validate())
    assertEquals(41.9028, placeCard.fields["latitude"]!!.jsonPrimitive.double, 0.0001)
    assertEquals(12.4964, placeCard.fields["longitude"]!!.jsonPrimitive.double, 0.0001)
  }

  @Test
  fun `cleanText strips bidi format controls and preserves UTF-16 surrogate pairs`() {
    val bidi = "Allerta\u202Evento\u200Bforte"
    assertEquals("Allerta vento forte", WeatherToolCards.cleanText(bidi, 80))

    // "ab" (2 UTF-16 chars) + "🌧" (2 UTF-16 surrogate chars): cutting at 3 must NOT leave lone high surrogate.
    val withEmoji = "ab\uD83C\uDF27c"
    val truncated = WeatherToolCards.cleanText(withEmoji, 3)
    assertEquals("ab", truncated)
    assertTrue(Charsets.UTF_8.newEncoder().canEncode(truncated!!))
  }

  @Test
  fun `invalid or incomplete card inputs return null instead of emitting invalid cards`() {
    assertNull(WeatherToolCards.weatherNow("Roma", "Ignoto", WeatherKind.UNKNOWN, 12.0, noon, zone))
    assertNull(WeatherToolCards.weatherNow("Roma", "Sereno", WeatherKind.CLEAR, Double.NaN, noon, zone))
    assertNull(WeatherToolCards.weatherHours("Roma", listOf(fusedHour(0, 12.0, WeatherKind.CLEAR)), zone))
    assertNull(WeatherToolCards.weatherWeek("Roma", listOf(
      DaySummary(LocalDate.of(2026, 12, 8), WeatherKind.CLEAR, 7.0, 15.0, 10.0, 0.0, null, null, null, null, emptyList()),
    )) { "Sereno" })
    assertNull(WeatherToolCards.placesPlace("Roma", 95.0, 12.5, null))
    assertNull(WeatherToolCards.placesPlace("Roma", 41.9, -181.0, null))
    assertNull(WeatherToolCards.alertSeverity("unknown-level"))
  }

  @Test
  fun `SearchPlaceTool attaches validated places_place card with raw coordinates`() = runTest {
    val torino = Place(id = 42L, name = "Torino", region = "Piemonte", latitude = 45.0703, longitude = 7.6869, zoneId = "Europe/Rome")
    val resolver = fakeResolver(foundPlaces = listOf(torino))

    val searchOut = SearchPlaceTool(resolver).run(
      buildJsonObject { put("nome", "Torino") },
      fakeContext(Locale.ITALIAN),
      ToolExecution(operationId = "search-1"),
    )
    assertEquals(ToolOutcome.COMPLETED, searchOut.result?.outcome)
    val searchCard = searchOut.result?.card
    assertNotNull(searchCard)
    assertEquals("places", searchCard!!.domain)
    assertEquals("place", searchCard.view)
    assertTrue(searchCard.validate())
    assertEquals(45.0703, searchCard.fields["latitude"]!!.jsonPrimitive.double, 0.0001)
    assertEquals(7.6869, searchCard.fields["longitude"]!!.jsonPrimitive.double, 0.0001)
  }

  @Test
  fun `RemovePlaceTool describe and execute share target resolution and refuse ambiguous matches`() = runTest {
    val milano = Place(10L, "Milano", "Lombardia", 45.4642, 9.19, "Europe/Rome")
    val rimini = Place(11L, "Rimini", "Emilia-Romagna", 44.0678, 12.5695, "Europe/Rome")
    val performed = mutableListOf<AssistantAction>()
    val sink = object : ActionSink {
      override suspend fun perform(action: AssistantAction): ActionOutcome {
        performed += action
        return ActionOutcome.DONE
      }
    }
    val tool = RemovePlaceTool(fakeResolver()) { listOf(Place.gps(), milano, rimini) }

    // Ambiguous query "Mi" matches both Milano and Rimini -> must describe ambiguity and refuse write.
    val ambArgs = buildJsonObject { put("luogo", "Mi") }
    val ambDesc = tool.describe(ambArgs, fakeContext(Locale.ITALIAN, sink))
    assertTrue(ambDesc.title.contains("ambigua", ignoreCase = true))
    assertTrue(ambDesc.detail!!.contains("Milano") && ambDesc.detail!!.contains("Rimini"))
    val ambOut = tool.run(ambArgs, fakeContext(Locale.ITALIAN, sink), ToolExecution("rm-amb"))
    assertEquals(ToolOutcome.ERROR, ambOut.result?.outcome)
    assertTrue("Ambiguous removal must perform zero writes", performed.isEmpty())

    // Unique substring "Mil" resolves to Milano in both describe() and execute().
    val uniqArgs = buildJsonObject { put("luogo", "Mil") }
    val uniqDesc = tool.describe(uniqArgs, fakeContext(Locale.ITALIAN, sink))
    assertTrue(uniqDesc.title.contains("Milano"))
    val uniqOut = tool.run(uniqArgs, fakeContext(Locale.ITALIAN, sink), ToolExecution("rm-uniq"))
    assertEquals(ToolOutcome.COMPLETED, uniqOut.result?.outcome)
    assertEquals("rm-uniq", uniqOut.result?.operation?.id)
    assertEquals(listOf(AssistantAction.RemovePlace(10L, "Milano")), performed)
  }

  @Test
  fun `DeleteObservationTool supports IT and EN latest and refuses ambiguous time queries`() = runTest {
    val t1 = Instant.parse("2026-12-08T09:00:00Z").toEpochMilli() // 10:00 CET
    val t2 = Instant.parse("2026-12-08T11:30:00Z").toEpochMilli() // 12:30 CET
    val obsLatest = Observation(id = 20L, timestampMillis = t2, condition = ObservedCondition.RAIN, latitude = 41.9, longitude = 12.5, placeName = "Roma")
    val obsOlder = Observation(id = 19L, timestampMillis = t1, condition = ObservedCondition.CLEAR, latitude = 41.9, longitude = 12.5, placeName = "Roma")
    val performed = mutableListOf<AssistantAction>()
    val sink = object : ActionSink {
      override suspend fun perform(action: AssistantAction): ActionOutcome {
        performed += action
        return ActionOutcome.DONE
      }
    }
    val tool = DeleteObservationTool { listOf(obsLatest, obsOlder) }

    // Ambiguous "1" matches both 10:00 and 12:30 -> must refuse without deleting.
    val ambArgs = buildJsonObject { put("quale", "1") }
    val ambDesc = tool.describe(ambArgs, fakeContext(Locale.ITALIAN, sink))
    assertTrue(ambDesc.title.contains("ambigua", ignoreCase = true))
    val ambOut = tool.run(ambArgs, fakeContext(Locale.ITALIAN, sink), ToolExecution("del-amb"))
    assertEquals(ToolOutcome.ERROR, ambOut.result?.outcome)
    assertTrue("Ambiguous delete must perform zero writes", performed.isEmpty())

    // English "last" resolves to obsLatest (12:30) in both describe() and execute().
    val enArgs = buildJsonObject { put("quale", "last") }
    val enDesc = tool.describe(enArgs, fakeContext(Locale.ENGLISH, sink))
    assertTrue(enDesc.detail!!.contains("12:30"))
    val enOut = tool.run(enArgs, fakeContext(Locale.ENGLISH, sink), ToolExecution("del-en"))
    assertEquals(ToolOutcome.COMPLETED, enOut.result?.outcome)
    assertEquals("del-en", enOut.result?.operation?.id)
    assertEquals(1, performed.size)
    assertEquals(20L, (performed.single() as AssistantAction.DeleteObservation).observationId)
  }

  @Test
  fun `SavePlaceTool describe shows resolved geocoded place and execute attaches places_place card`() = runTest {
    val torino = Place(id = 42L, name = "Torino", region = "Piemonte", latitude = 45.0703, longitude = 7.6869, zoneId = "Europe/Rome")
    val performed = mutableListOf<AssistantAction>()
    val sink = object : ActionSink {
      override suspend fun perform(action: AssistantAction): ActionOutcome {
        performed += action
        return ActionOutcome.DONE
      }
    }
    val tool = SavePlaceTool(fakeResolver(foundPlaces = listOf(torino))) { emptyList() }
    val args = buildJsonObject { put("nome", "tor") }

    val desc = tool.describe(args, fakeContext(Locale.ITALIAN, sink))
    assertTrue("Confirmation must show resolved place Torino, not raw query", desc.title.contains("Torino"))
    assertTrue(desc.detail!!.contains("Piemonte"))

    val out = tool.run(args, fakeContext(Locale.ITALIAN, sink), ToolExecution("save-op"))
    assertEquals(ToolOutcome.COMPLETED, out.result?.outcome)
    assertEquals("save-op", out.result?.operation?.id)
    assertEquals(listOf(AssistantAction.SavePlace(torino)), performed)
    val card = out.result?.card
    assertNotNull(card)
    assertEquals("places", card!!.domain)
    assertEquals("place", card.view)
    assertTrue(card.validate())
  }

  @Test
  fun `every write tool in WRITES has needsConfirmation, localized describe, and typed ToolOperationRef`() = runTest {
    val torino = Place(id = 42L, name = "Torino", region = "Piemonte", latitude = 45.0703, longitude = 7.6869, zoneId = "Europe/Rome")
    val obs = Observation(id = 7L, timestampMillis = noon, condition = ObservedCondition.RAIN, latitude = 41.9, longitude = 12.5, placeName = "Roma")
    val resolver = fakeResolver(foundPlaces = listOf(torino))
    val writeTools: List<Pair<WeatherTool, JsonObject>> = listOf(
      StartBurstTool(burstRunning = { false }, calibrationRunning = { false }) to JsonObject(emptyMap()),
      RecordObservationTool() to buildJsonObject { put("condizione", "rain") },
      SavePlaceTool(resolver) { emptyList() } to buildJsonObject { put("nome", "Torino") },
      RemovePlaceTool(resolver) { listOf(torino) } to buildJsonObject { put("luogo", "Torino") },
      DeleteObservationTool { listOf(obs) } to buildJsonObject { put("quale", "ultima") },
      CalibrationStateTool { null to null } to buildJsonObject { put("avvia", "si") },
    )
    assertEquals(WeatherTool.WRITES, writeTools.map { it.first.name }.toSet())

    for ((tool, args) in writeTools) {
      assertTrue("Write tool ${tool.name} must require confirmation", tool.needsConfirmation)
      val itDesc = tool.describe(args, fakeContext(Locale.ITALIAN))
      val enDesc = tool.describe(args, fakeContext(Locale.ENGLISH))
      assertNotNull("Missing IT describe() on ${tool.name}", itDesc)
      assertNotNull("Missing EN describe() on ${tool.name}", enDesc)
      assertTrue("Blank IT title on ${tool.name}", itDesc!!.title.isNotBlank())
      assertTrue("Blank EN title on ${tool.name}", enDesc!!.title.isNotBlank())
      assertNotEquals("IT and EN describe() must differ on ${tool.name}", itDesc.title, enDesc.title)

      val execId = "exec-${tool.name}"
      val out = tool.run(args, fakeContext(Locale.ITALIAN), ToolExecution(operationId = execId))
      assertEquals("Typed outcome missing on ${tool.name}", ToolOutcome.COMPLETED, out.result?.outcome)
      assertEquals("OperationRef missing on ${tool.name}", execId, out.result?.operation?.id)
      assertFalse(out.text.startsWith("errore"))
    }
  }

  @Test
  fun `DeleteObservationTool distinguishes two same-minute same-condition observations by exact id`() = runTest {
    val obs1 = Observation(
      id = 101L,
      timestampMillis = noon + 10_000L, // 12:00:10
      condition = ObservedCondition.RAIN,
      latitude = 41.9,
      longitude = 12.5,
      placeName = "Roma",
    )
    val obs2 = Observation(
      id = 102L,
      timestampMillis = noon + 40_000L, // 12:00:40 — stessa minuta, stessa condizione!
      condition = ObservedCondition.RAIN,
      latitude = 41.9,
      longitude = 12.5,
      placeName = "Roma",
    )
    var currentRecent = listOf(obs1)
    var deletedId: Long? = null
    val ctx = ToolContext(
      sourcesProvider = { error("unused") },
      unitsProvider = { error("unused") },
      resourcesProvider = { error("unused") },
      locale = Locale.ITALIAN,
      zone = ZoneId.of("Europe/Rome"),
      nowMillis = noon + 50_000L,
      selected = null,
      actionsEnabled = true,
      actions = object : ActionSink {
        override suspend fun perform(action: AssistantAction): ActionOutcome {
          if (action is AssistantAction.DeleteObservation) {
            deletedId = action.observationId
          }
          return ActionOutcome.DONE
        }
      },
    )
    val tool = DeleteObservationTool { currentRecent }
    val args = buildJsonObject { put("quale", "ultima") }

    // 1. describe() vede obs1 e calcola targetKey con id=101.
    val desc1 = tool.describe(args, ctx)
    val key1 = tool.confirmationTargetKey(args, ctx)

    // 2. Arriva obs2 nella STESSA minuta con la STESSA condizione: il testo umano e' identico,
    //    ma confirmationTargetKey e' diverso (`obs:102:...` != `obs:101:...`)!
    currentRecent = listOf(obs2, obs1)
    val desc2 = tool.describe(args, ctx)
    val key2 = tool.confirmationTargetKey(args, ctx)
    assertEquals("Le due osservazioni nella stessa minuta producono testo di conferma identico", desc1, desc2)
    assertNotEquals("confirmationTargetKey DEVE distinguere obs1 da obs2 per id/timestamp!", key1, key2)

    // 3. execute() con expectedTargetKey=key1 DEVE rifiutare e NON cancellare obs2!
    val out = tool.run(args, ctx.withExpectedTargetKey(key1), ToolExecution(operationId = "op-obs-drift"))
    assertEquals(ToolOutcome.ERROR, out.result?.outcome)
    assertEquals("obs2 non deve mai essere cancellata da una conferma per obs1", null, deletedId)
  }
}
