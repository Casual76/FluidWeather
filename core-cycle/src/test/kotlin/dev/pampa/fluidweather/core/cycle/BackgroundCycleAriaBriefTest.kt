package dev.pampa.fluidweather.core.cycle

import dev.pampa.fluidweather.core.model.AppNotification
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.NotificationUrgency
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BackgroundCycleAriaBriefTest {

  private fun baseSummary() = AppNotification(
    id = 7,
    channel = NotificationChannelKind.DAILY_SUMMARY,
    urgency = NotificationUrgency.INFO,
    title = "Firenze · 14° / 22°",
    text = "Pioggia nel pomeriggio.",
    bigText = "Mattina serena, pioggia dalle 15.",
  )

  @Test
  fun `formatAriaBriefNote aggiunge prefisso Aria, rimuove caratteri controllo e tronca su code point`() {
    assertEquals(
      "Aria: Porta l'ombrello per il pomeriggio.",
      BackgroundCycle.formatAriaBriefNote("  Porta\nl'ombrello\u202E per il pomeriggio.\u200B "),
    )
    assertEquals(
      "Aria: Gia' etichettata",
      BackgroundCycle.formatAriaBriefNote("Aria: Gia' etichettata"),
    )
    assertNull(BackgroundCycle.formatAriaBriefNote("   \u200B\n "))

    // Troncamento con emoji (coppie surrogate UTF-16) senza mai spezzare il code point.
    val emojiNote = "🌧".repeat(250)
    val truncated = BackgroundCycle.formatAriaBriefNote(emojiNote, maxCodePoints = 20)!!
    assertTrue(truncated.startsWith("Aria: "))
    assertEquals(20, truncated.codePointCount(0, truncated.length))
    assertFalse(Character.isHighSurrogate(truncated.last()))
  }

  @Test
  fun `enrichDailySummaryWithAria appende nota, ripiega su errore e propaga CancellationException`() = runBlocking {
    val summary = baseSummary()

    // Enricher null -> riepilogo invariato.
    assertEquals(summary, BackgroundCycle.enrichDailySummaryWithAria(summary, 1000L, null))

    // Nota valida -> appesa a bigText con etichetta Aria:.
    val enriched = BackgroundCycle.enrichDailySummaryWithAria(summary, 1000L) { _, _ ->
      "Giacca leggera al mattino, ombrello dalle 15."
    }
    assertEquals(
      "Mattina serena, pioggia dalle 15.\n\nAria: Giacca leggera al mattino, ombrello dalle 15.",
      enriched.bigText,
    )

    // Eccezione dell'enricher -> fail-open al riepilogo deterministico.
    val fallback = BackgroundCycle.enrichDailySummaryWithAria(summary, 1000L) { _, _ ->
      throw IllegalStateException("PampAI offline")
    }
    assertEquals(summary, fallback)

    // CancellationException -> sempre propagata!
    try {
      BackgroundCycle.enrichDailySummaryWithAria(summary, 1000L) { _, _ ->
        throw CancellationException("wipe")
      }
      fail("CancellationException doveva essere propagata")
    } catch (_: CancellationException) {
      // Atteso.
    }
  }
}
