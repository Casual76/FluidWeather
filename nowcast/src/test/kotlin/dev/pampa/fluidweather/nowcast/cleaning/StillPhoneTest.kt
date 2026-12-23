package dev.pampa.fluidweather.nowcast.cleaning

import dev.pampa.fluidweather.core.model.ActivityKind
import dev.pampa.fluidweather.core.model.GroundPoint
import dev.pampa.fluidweather.core.model.PressureSample
import dev.pampa.fluidweather.core.model.SampleSource
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Random
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Chi sta fermo a quota nota non deve accorgersi di niente di cio' che serve a chi si muove: le uscite sono le stesse, bit
 * per bit, di prima che il motore imparasse a cambiare posto (`615ed5db`). Le impronte vengono da quel codice.
 */
class StillPhoneTest {
  private val start = 1_781_517_600_000L

  /** Quattro giorni: tempo qualunque, una burrasca di cinque hPa l'ora, un groppo, letture sbagliate, giri saltati. */
  private fun series(cadenceMinutes: Int, readings: Int, altitude: (Random) -> Double?, wander: Double): List<PressureSample> {
    val random = Random(cadenceMinutes * 31L + readings)
    return (0 until 4 * 1_440 / cadenceMinutes).filter { random.nextDouble() > 0.08 }.flatMap { step ->
      val at = start + step * cadenceMinutes * 60_000L + (random.nextDouble() * 90_000).toLong()
      val hour = (at - start) / 3_600_000.0
      val storm = 5.0 * max(0.0, minOf(hour - 40.0, 6.0)) - 3.0 * max(0.0, minOf(hour - 50.0, 10.0))
      val squall = if (hour in 70.0..70.8) 4.0 else 0.0
      val glitch = if (random.nextDouble() < 0.01) -1.2 else 0.0
      val sea = 1005.0 + 4.0 * sin(2 * PI * hour / 60.0) + 1.1 * sin(2 * PI * hour / 12.0) - storm + squall + glitch
      val metres = altitude(random)
      val latitude = 43.8 + if (random.nextDouble() < 0.3) wander / 111.195 else 0.0
      List(readings) { i ->
        PressureSample(
          at + i * 1_000L, sea + random.nextGaussian() * 0.03, SampleSource.PERIODIC, "b$step".takeIf { readings > 1 }, metres, latitude, 11.2,
          ActivityKind.STILL, 90,
        )
      }
    }
  }

  /** [full]: con tutto cio' che l'app sa, posto di casa, terreno, quota ricordata, precisione delle posizioni e previsione. */
  private fun fingerprint(samples: List<PressureSample>, full: Boolean): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fun add(value: Double) = digest.update(ByteBuffer.allocate(8).putLong(value.toRawBits()).array())
    for (day in 1..8) {
      val now = start + day * 12 * 3_600_000L
      val window = samples.filter { it.timestampMillis in now - 24 * 3_600_000L..now }
      val result = if (!full) CleaningPipeline().process(window, referenceAltitudeMeters = 60.0, latitude = 43.8, longitude = 11.2) else {
        CleaningPipeline().process(
          window.map { it.copy(horizontalAccuracyMeters = if (it.latitude == 43.8) 30.0 else 1_800.0) }, referenceAltitudeMeters = 60.0, referencePlace = 43.8 to 11.2,
          grounds = listOf(GroundPoint(43.8, 11.2, 15.0, 30.0, altitudeMeters = 60.0)), forecast = { 1_010.0 + it % 7 }, latitude = 43.8, longitude = 11.2,
        )
      }
      for (point in result.filtered) {
        for (value in listOf(point.levelHpa, point.trendHpaPerHour, point.levelSigmaHpa, point.trendSigmaHpaPerHour)) add(value)
      }
      for (point in result.cleaned) add(point.seaLevelPressureHpa)
      result.dynamics?.let { add(it.slope3hHpaPerHour ?: 0.0) }
    }
    return digest.digest().take(8).joinToString("") { "%02x".format(it) }
  }

  @Test
  fun `fermo a quota nota e' tutto identico al bit`() {
    for (full in listOf(false, true)) assertEquals("con tutto cio' che l'app sa: $full", EXPECTED, prints(full))
  }

  private fun prints(full: Boolean): String = listOf(
    "massima" to series(5, 5, { 60.0 }, wander = 0.0),
    "bilanciata" to series(15, 5, { 60.0 }, wander = 2.0),
    "risparmio" to series(30, 5, { 60.0 }, wander = 0.0),
    "minima" to series(20, 1, { 60.0 }, wander = 0.0),
    "GPS che balla" to series(15, 5, { 60.0 + it.nextGaussian() * 6 }, wander = 0.0),
    "GPS che balla molto" to series(15, 5, { 60.0 + it.nextGaussian() * 15 }, wander = 0.0),
    "quota una volta su tre" to series(15, 5, { if (it.nextInt(3) == 0) 60.0 else null }, wander = 2.0),
  ).joinToString("\n") { (name, samples) -> "$name ${fingerprint(samples, full)}" }

  private companion object {
    /** Presa su x86: su un altro processore seni e potenze possono cambiare l'ultimo bit. */
    val EXPECTED = """
      massima 2cf38c27855ee1cf
      bilanciata 5925edccee5ceadb
      risparmio e7ab8cc7e00c64d5
      minima d72b204350bf009c
      GPS che balla c96e5e29b71306e9
      GPS che balla molto 18b8d4f1fc3ed821
      quota una volta su tre 73cce11f0abaaff7
    """.trimIndent()
  }
}
