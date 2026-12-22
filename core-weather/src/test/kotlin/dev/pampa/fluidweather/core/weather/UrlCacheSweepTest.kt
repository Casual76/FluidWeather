package dev.pampa.fluidweather.core.weather

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** C11 · Le risposte dei provider hanno un tetto d'eta' e di spazio: ogni coordinata nuova lasciava file per sempre. */
class UrlCacheSweepTest {
  @get:Rule val temporary = TemporaryFolder()

  private val day = 86_400_000L
  private var now = 1_788_220_800_000L
  private val forever = Long.MAX_VALUE

  private fun bodies(dir: File) = dir.listFiles().orEmpty().count { it.extension == "json" }

  @Test fun `oltre una settimana la risposta e i suoi validatori spariscono, le altre restano`() {
    val dir = temporary.newFolder()
    val cache = UrlCache(dir) { now }
    cache.write("https://a", "vecchia", etag = "x")
    now += 5 * day
    cache.write("https://b", "recente")
    now += 3 * day
    cache.write("https://c", "nuova")
    assertNull(cache.readTimed("https://a", forever))
    assertEquals("recente", cache.readTimed("https://b", forever)?.text)
    assertEquals("nuova", cache.readTimed("https://c", forever)?.text)
    assertTrue("niente validatori orfani", dir.listFiles().orEmpty().none { it.extension == "meta" })
  }

  @Test fun `oltre il tetto di spazio escono le piu' vecchie`() {
    val dir = temporary.newFolder()
    val cache = UrlCache(dir) { now }
    val big = "x".repeat((UrlCache.MAX_BYTES / 4).toInt())
    for (index in 0 until 6) {
      now += 2 * UrlCache.SWEEP_INTERVAL_MILLIS
      cache.write("https://grande/$index", big)
    }
    assertTrue(dir.listFiles().orEmpty().sumOf { it.length() } <= UrlCache.MAX_BYTES + big.length)
    assertNull(cache.readTimed("https://grande/0", forever))
    assertNotNull(cache.readTimed("https://grande/5", forever))
  }

  @Test fun `chi ha migliaia di file se li toglie un po' per volta, senza fermare chi scrive`() {
    val dir = temporary.newFolder()
    val old = UrlCache.MAX_SWEPT_FILES + 200
    repeat(old) { File(dir, "vecchio$it.json").apply { writeText("{}"); setLastModified(now - 30 * day) } }
    val cache = UrlCache(dir) { now }
    cache.write("https://a", "1")
    assertEquals(200 + 1, bodies(dir))
    // Nella stessa ora non si ripassa; poi si finisce.
    cache.write("https://b", "2")
    assertEquals(200 + 2, bodies(dir))
    now += UrlCache.SWEEP_INTERVAL_MILLIS
    cache.write("https://c", "3")
    assertEquals(3, bodies(dir))
  }

  @Test fun `un temporaneo in corso non si tocca`() {
    val dir = temporary.newFolder()
    val running = File(dir, "x.json123.part").apply { writeText("a meta'") }
    val dead = File(dir, "y.json456.part").apply { writeText("morto"); setLastModified(System.currentTimeMillis() - 2 * 3_600_000L) }
    UrlCache(dir) { now }.write("https://a", "1")
    assertTrue(running.exists())
    assertFalse(dead.exists())
  }
}
