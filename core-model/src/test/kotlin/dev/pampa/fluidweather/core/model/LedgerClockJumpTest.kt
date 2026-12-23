package dev.pampa.fluidweather.core.model

import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

/** P1 · Il registro degli avvisi scritto col telefono avanti: rimessa l'ora, cio' che ricorda «di domani» non zittisce niente. */
class LedgerClockJumpTest {
  private val now = 1_781_517_600_000L
  private val hour = 3_600_000L
  private val day = 24 * hour
  private fun epochDay(at: Long) = Instant.ofEpochMilli(at).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay()

  /** Il registro com'e' dopo una giornata qualunque, se il telefono segna [at]. */
  private fun written(at: Long) = NotificationLedger(
    nowcastAlertAtMillis = at - hour, nowcastAlertProbability = 0.8, nowcastAlertActive = true, nowcastShownUntilMillis = at + 5 * hour,
    precipitationOnsetMillis = at + hour, precipitationEndMillis = at + 5 * hour, rainOpenAtMillis = at - hour,
    // La fine gia' detta si segue mentre slitta, anche oltre le due ore dell'inizio.
    rainEndSaid = true, rainSeenAtMillis = at, rainKind = WeatherKind.SNOW, rainOnset = OnsetNotice(OnsetWord.LIKELY, at + 5 * hour, 7),
    rainEpisodeActive = true, rainEpisodeClearSinceMillis = at - hour, rainEpisodeEtaMillis = at + hour, rainPlaceKey = "gps",
    rainElsewhere = mapOf("place-7" to RainMemory(at + hour, at + 5 * hour, true, null, at + hour, at, at, true, WeatherKind.RAIN, OnsetNotice(OnsetWord.POSSIBLE, at + hour, null))),
    officialAlertIds = listOf("a"), summaryEpochDay = epochDay(at), ordinarySentEpochDay = epochDay(at),
    lastSummaryMaxTempC = 20.0, lastSummaryMaxTempDay = epochDay(at), lastCycleAtMillis = at, lastCycleNote = "nota",
    routineNotifiedKeys = listOf("w@${at + hour}"), snoozedUntilMillis = at + NotificationLedger.SNOOZE_MILLIS,
    officialLineages = mapOf("vento" to OfficialLineageMark(2, now + 5 * hour, missedAtMillis = at - hour)),
  )

  @Test fun `quello di adesso resta com'e'`() {
    for (late in listOf(0L, hour / 2)) assertEquals(written(now).copy(snoozedUntilMillis = null), written(now).asOf(now + late, ZoneOffset.UTC).copy(snoozedUntilMillis = null))
    assertEquals(now + NotificationLedger.SNOOZE_MILLIS, written(now).asOf(now, ZoneOffset.UTC).snoozedUntilMillis)
    // L'orologio che si corregge di qualche minuto non fa dimenticare niente.
    assertEquals(written(now), written(now).asOf(now - 4 * 60_000L, ZoneOffset.UTC))
  }

  @Test fun `quello scritto un anno avanti si dimentica, in ogni posto`() {
    val kept = NotificationLedger(
      nowcastAlertActive = true, rainPlaceKey = "gps", rainElsewhere = mapOf("place-7" to RainMemory()), officialAlertIds = listOf("a"),
      lastSummaryMaxTempC = 20.0, lastCycleNote = "nota",
      // L'allerta resta con le sue date; il primo controllo che non l'ha trovata va rifatto, o resterebbe in tendina un anno.
      officialLineages = mapOf("vento" to OfficialLineageMark(2, now + 5 * hour)),
    )
    assertEquals(kept, written(now + 365 * day).asOf(now, ZoneOffset.UTC))
  }
}
