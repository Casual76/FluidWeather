package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.ForecastBundle
import dev.pampa.fluidweather.core.model.FusionVariables
import dev.pampa.fluidweather.core.model.HourlyPoint
import dev.pampa.fluidweather.core.model.PendingPrediction
import dev.pampa.fluidweather.core.model.WeatherKind
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifierAndFusionTest {

  private val now = 1_700_000_000_000L

  private fun descriptorId(index: Int) = listOf(
    ProviderRegistry.OPEN_METEO,
    ProviderRegistry.OPEN_METEO_ICON,
    ProviderRegistry.MET_NORWAY,
  )[index]

  private fun bundle(
    providerId: String,
    temperatureAt: (hourFromNow: Int) -> Double?,
    kind: WeatherKind? = null,
    latitude: Double = 43.83,
    longitude: Double = 11.2,
  ): ProviderFetch {
    val descriptor = ProviderRegistry.all.first { it.id == providerId }
    val hours = (-6..24).map { h ->
      HourlyPoint(
        timestampMillis = now + h * 3_600_000L,
        temperatureC = temperatureAt(h),
        pressureMslHpa = 1013.0,
        precipitationMm = 0.0,
        cloudCoverPercent = 50.0,
        windSpeedKmh = 10.0,
        kind = kind,
      )
    }
    return ProviderFetch(descriptor, ForecastBundle(providerId, now, latitude, longitude, hours), null)
  }

  @Test
  fun `il verificatore semina, aspetta, e giudica contro la mediana`() = runTest {
    val store = InMemoryVerificationStore()
    var clock = now
    val verifier = ForecastVerifier(store, clock = { clock })

    val fetches = listOf(
      bundle(descriptorId(0), { 20.0 }),
      bundle(descriptorId(1), { 22.0 }),
      bundle(descriptorId(2), { 21.0 }),
    )
    verifier.registerPending(fetches)
    // 3 provider x 5 variabili x 5 orizzonti.
    assertEquals(75, store.pending.size)

    // Tre ore dopo: i +1h e +3h sono scaduti; la verita' per la temperatura e' la mediana (21).
    clock = now + 3 * 3_600_000L
    verifier.settle(fetches)

    val judged = store.verifications.filter { it.variable == FusionVariables.TEMPERATURE }
    assertEquals(6, judged.size) // 3 provider x 2 orizzonti scaduti
    assertEquals(1.0, judged.first { it.providerId == descriptorId(0) }.absoluteError, 1e-9)
    assertEquals(0.0, judged.first { it.providerId == descriptorId(2) }.absoluteError, 1e-9)
    // Le pendenti scadute sono state saldate e tolte.
    assertTrue(store.pending.none { it.targetTimestampMillis <= clock })
  }

  @Test
  fun `le previsioni si seminano col punto del bundle`() = runTest {
    val store = InMemoryVerificationStore()
    val verifier = ForecastVerifier(store, clock = { now })

    verifier.registerPending(listOf(bundle(descriptorId(0), { 20.0 }, latitude = 43.832, longitude = 11.199)))

    assertTrue(store.pending.isNotEmpty())
    assertTrue(store.pending.all { it.latitude == 43.832 && it.longitude == 11.199 })
  }

  @Test
  fun `la verita' di un altro posto non giudica`() = runTest {
    val store = InMemoryVerificationStore()
    var clock = now
    val verifier = ForecastVerifier(store, clock = { clock })
    // Seminata a Sesto (43,83), giudicata con tre bundle a 13 km piu' a nord (43,95).
    store.pending += PendingPrediction(descriptorId(0), FusionVariables.TEMPERATURE, now + 3_600_000L, 20.0, now, 43.83, 11.2)
    clock = now + 2 * 3_600_000L
    val altrove = listOf(
      bundle(descriptorId(0), { 25.0 }, latitude = 43.95),
      bundle(descriptorId(1), { 25.0 }, latitude = 43.95),
      bundle(descriptorId(2), { 25.0 }, latitude = 43.95),
    )

    verifier.settle(altrove)
    assertTrue("nessun giudizio con la mediana di un altro posto", store.verifications.isEmpty())
    assertEquals(1, store.pending.size)

    // Con tre bundle del posto (a meno di un km) si giudica.
    verifier.settle(
      listOf(
        bundle(descriptorId(0), { 21.0 }, latitude = 43.835),
        bundle(descriptorId(1), { 21.0 }, latitude = 43.835),
        bundle(descriptorId(2), { 21.0 }, latitude = 43.835),
      ),
    )
    assertEquals(1.0, store.verifications.single().absoluteError, 1e-9)
    assertTrue(store.pending.isEmpty())
  }

  @Test
  fun `una riga di prima, senza punto, si giudica come allora`() = runTest {
    val store = InMemoryVerificationStore()
    var clock = now
    val verifier = ForecastVerifier(store, clock = { clock })
    store.pending += PendingPrediction(descriptorId(0), FusionVariables.TEMPERATURE, now + 3_600_000L, 20.0, now)
    clock = now + 2 * 3_600_000L

    verifier.settle(
      listOf(
        bundle(descriptorId(0), { 22.0 }, latitude = 43.95),
        bundle(descriptorId(1), { 22.0 }, latitude = 43.95),
        bundle(descriptorId(2), { 22.0 }, latitude = 43.95),
      ),
    )

    assertEquals(2.0, store.verifications.single().absoluteError, 1e-9)
  }

  @Test
  fun `senza quorum non si giudica`() = runTest {
    val store = InMemoryVerificationStore()
    var clock = now
    val verifier = ForecastVerifier(store, minTruthOpinions = 3, clock = { clock })

    store.pending += PendingPrediction(descriptorId(0), FusionVariables.TEMPERATURE, now + 3_600_000L, 20.0, now)
    clock = now + 2 * 3_600_000L
    // Solo due opinioni fresche: niente mediana, niente giudizio, la pendente resta.
    verifier.settle(listOf(bundle(descriptorId(0), { 20.0 }), bundle(descriptorId(1), { 22.0 })))

    assertTrue(store.verifications.isEmpty())
    assertEquals(1, store.pending.size)
  }

  @Test
  fun `la fusione e' una media pesata tracciabile`() = runTest {
    val store = InMemoryVerificationStore()
    val fusion = ForecastFusion(ProviderScoreboard(store, clock = { now }))

    val fetches = listOf(
      bundle(descriptorId(0), { 20.0 }),
      bundle(descriptorId(1), { 24.0 }),
    )
    val fused = fusion.fuse(fetches, 43.83, 11.2, now)

    val hour = fused.hours.first { it.timestampMillis == now + 3_600_000L }
    val temperature = hour.values.getValue(FusionVariables.TEMPERATURE)
    // Priori Europa: ICON 1.0, best_match 0.9 -> fuso piu' vicino a 24 che a 20.
    assertTrue(temperature.value in 20.0..24.0)
    assertTrue(temperature.value > 22.0)
    // Tracciabilita': i contributi ci sono tutti e i pesi normalizzati sommano a uno.
    assertEquals(2, temperature.contributions.size)
    assertEquals(1.0, temperature.contributions.sumOf { it.weight }, 1e-9)
  }

  @Test
  fun `l'override usa solo il provider scelto dove arriva`() = runTest {
    val store = InMemoryVerificationStore()
    val fusion = ForecastFusion(ProviderScoreboard(store, clock = { now }))

    val fetches = listOf(
      bundle(descriptorId(0), { 20.0 }),
      bundle(descriptorId(1), { if (it <= 6) 24.0 else null }), // ICON arriva solo a +6h
    )
    val fused = fusion.fuse(fetches, 43.83, 11.2, now, onlyProviderId = descriptorId(1))

    val early = fused.hours.first { it.timestampMillis == now + 3_600_000L }
    assertEquals(24.0, early.values.getValue(FusionVariables.TEMPERATURE).value, 1e-9)
    assertEquals(1, early.values.getValue(FusionVariables.TEMPERATURE).contributions.size)

    // Dove l'override non copre, la cascata riprende: nessun buco nel forecast.
    val late = fused.hours.first { it.timestampMillis == now + 12 * 3_600_000L }
    assertEquals(20.0, late.values.getValue(FusionVariables.TEMPERATURE).value, 1e-9)
  }

  @Test
  fun `la condizione la dice il provider col peso maggiore`() = runTest {
    val store = InMemoryVerificationStore()
    val fusion = ForecastFusion(ProviderScoreboard(store, clock = { now }))

    val fetches = listOf(
      bundle(descriptorId(0), { 20.0 }, kind = WeatherKind.CLEAR),
      bundle(descriptorId(1), { 24.0 }, kind = WeatherKind.RAIN), // ICON: prior piu' alto in Europa
    )
    val fused = fusion.fuse(fetches, 43.83, 11.2, now)

    assertEquals(WeatherKind.RAIN, fused.hours.first().kind)
  }

  @Test
  fun `la fusione normalizza le cumulate da 3 ore a mm per ora senza mescolarle con quelle da 1 ora`() = runTest {
    val store = InMemoryVerificationStore()
    val fusion = ForecastFusion(ProviderScoreboard(store, clock = { now }))
    val hour = 3_600_000L

    // Open-Meteo (passo 1h PRECEDING): le righe +1,+2,+3 dicono 2.0 mm caduti nell'ora prima, le altre 0.0.
    val omDescriptor = ProviderRegistry.all.first { it.id == ProviderRegistry.OPEN_METEO }
    val omBundle = ForecastBundle(
      providerId = omDescriptor.id,
      fetchedAtMillis = now,
      latitude = 43.83,
      longitude = 11.2,
      hourly = (0..6).map { h ->
        HourlyPoint(
          timestampMillis = now + h * hour,
          precipitationMm = if (h in 1..3) 2.0 else 0.0,
        )
      },
      hourlyPrecipitation = dev.pampa.fluidweather.core.model.PrecipitationAccumulation(
        durationMillis = hour,
        anchor = dev.pampa.fluidweather.core.model.AccumulationAnchor.PRECEDING,
      ),
    )

    // OpenWeatherMap (passo 3h PRECEDING): 6.0 mm su (0..+3h] (= 2.0 mm/h!) e 0.0 mm su (+3..+6h].
    val owmDescriptor = ProviderRegistry.all.first { it.id == ProviderRegistry.OPENWEATHERMAP }
    val owmBundle = ForecastBundle(
      providerId = owmDescriptor.id,
      fetchedAtMillis = now,
      latitude = 43.83,
      longitude = 11.2,
      hourly = listOf(
        HourlyPoint(timestampMillis = now + 3 * hour, precipitationMm = 6.0),
        HourlyPoint(timestampMillis = now + 6 * hour, precipitationMm = 0.0),
      ),
      hourlyPrecipitation = dev.pampa.fluidweather.core.model.PrecipitationAccumulation(
        durationMillis = 3 * hour,
        anchor = dev.pampa.fluidweather.core.model.AccumulationAnchor.PRECEDING,
      ),
    )

    val fused = fusion.fuse(
      fetches = listOf(
        ProviderFetch(omDescriptor, omBundle, null),
        ProviderFetch(owmDescriptor, owmBundle, null),
      ),
      latitude = 43.83,
      longitude = 11.2,
      nowMillis = now,
    )

    // Nelle tre ore che cominciano a +0h, +1h, +2h entrambi valgono 2.0 mm/h -> la media pesata DEVE essere esattamente
    // 2.0 mm/h (mai 4.0!).
    for (h in 0..2) {
      val fusedMm = fused.hours.first { it.timestampMillis == now + h * hour }
        .values.getValue(FusionVariables.PRECIPITATION).value
      assertEquals("Ora +${h}h deve fondere 2.0 mm/h con 6.0mm/3h=2.0 mm/h", 2.0, fusedMm, 1e-9)
    }
    // Da +3h (dentro (+3h..+6h]): deve prendere il secchio +6h (0.0 mm/h), NON sbordare dal +3h!
    val hour4Mm = fused.hours.first { it.timestampMillis == now + 3 * hour }
      .values.getValue(FusionVariables.PRECIPITATION).value
    assertEquals("L'ora che comincia a +3h appartiene all'intervallo PRECEDING (+3..+6h] da 0.0 mm/h", 0.0, hour4Mm, 1e-9)

    // L'ora che comincia a +6h (la riga +7h di Open-Meteo) e' fuori dall'ultimo secchio 3h di OWM: non deve trascinarne il valore.
    val omWith7 = omBundle.copy(
      hourly = omBundle.hourly + HourlyPoint(timestampMillis = now + 7 * hour, precipitationMm = 4.0),
    )
    val fused7 = fusion.fuse(
      fetches = listOf(
        ProviderFetch(omDescriptor, omWith7, null),
        ProviderFetch(owmDescriptor, owmBundle, null),
      ),
      latitude = 43.83,
      longitude = 11.2,
      nowMillis = now,
    )
    val hour7 = fused7.hours.first { it.timestampMillis == now + 6 * hour }
      .values.getValue(FusionVariables.PRECIPITATION)
    assertEquals("Fuori dal secchio 3h di OWM deve restare il solo contributo Open-Meteo", 1, hour7.contributions.size)
    assertEquals(4.0, hour7.value, 1e-9)
  }
}
