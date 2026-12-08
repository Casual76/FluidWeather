package dev.pampa.fluidweather.core.ai

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class LegacyByokCleanupTest {

  private lateinit var tempDir: File

  @Before
  fun setUp() {
    tempDir = Files.createTempDirectory("legacy-byok-cleanup-test").toFile()
  }

  @After
  fun tearDown() {
    tempDir.deleteRecursively()
  }

  @Test
  fun `runStrict deletes legacy datastore files, ai cache, and invokes keystore alias cleanup`() {
    val filesDir = File(tempDir, "files").apply { mkdirs() }
    val datastoreDir = File(filesDir, "datastore").apply { mkdirs() }
    val keysFile = File(datastoreDir, "ai_keys.preferences_pb").apply { writeText("secret") }
    val legacyPrefs = File(datastoreDir, "ai.preferences_pb").apply { writeText("old") }
    val keepFile = File(datastoreDir, "aria_preferences.preferences_pb").apply { writeText("keep") }
    val cacheDir = File(tempDir, "cache").apply { mkdirs() }
    val aiCache = File(cacheDir, "ai").apply {
      mkdirs()
      File(this, "stale.json").writeText("{}")
    }

    val deletedAliases = mutableListOf<String>()
    LegacyByokCleanup.runStrict(filesDir, cacheDir) { alias -> deletedAliases += alias }

    assertFalse(keysFile.exists())
    assertFalse(legacyPrefs.exists())
    assertTrue("Non-legacy datastore files must be preserved", keepFile.exists())
    assertFalse(aiCache.exists())
    assertEquals(listOf(LegacyByokCleanup.LEGACY_KEYSTORE_ALIAS), deletedAliases)
  }

  @Test
  fun `runStrict throws IOException when a legacy file or keystore alias cannot be removed`() {
    val filesDir = File(tempDir, "files").apply { mkdirs() }
    val datastoreDir = File(filesDir, "datastore").apply { mkdirs() }
    // A non-empty directory at the legacy file path cannot be removed with File.delete().
    val undeletable = File(datastoreDir, "ai_keys.preferences_pb").apply {
      mkdirs()
      File(this, "nested").writeText("locked")
    }
    val cacheDir = File(tempDir, "cache").apply { mkdirs() }

    try {
      LegacyByokCleanup.runStrict(filesDir, cacheDir) {}
      fail("Expected IOException when legacy datastore entry cannot be deleted")
    } catch (_: IOException) {
      // Expected
    }

    // Clean up directory and verify keystore failure is also propagated (not swallowed).
    undeletable.deleteRecursively()
    try {
      LegacyByokCleanup.runStrict(filesDir, cacheDir) {
        throw IOException("Keystore unavailable")
      }
      fail("Expected IOException when keystore alias deletion fails")
    } catch (_: IOException) {
      // Expected
    }
  }
}
