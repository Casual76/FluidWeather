package dev.pampa.fluidweather.core.data

import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.pampa.fluidweather.core.data.NotificationLedgerStore.Codec.toLedger
import dev.pampa.fluidweather.core.data.NotificationLedgerStore.Codec.write
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.OfficialLineageMark
import dev.pampa.fluidweather.core.model.OnsetNotice
import dev.pampa.fluidweather.core.model.OnsetWord
import dev.pampa.fluidweather.core.model.RainMemory
import dev.pampa.fluidweather.core.model.WeatherKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationLedgerCodecTest {

  @Test
  fun `le famiglie di allerte tornano indietro con e senza l'id ereditato`() {
    val ledger = NotificationLedger(
      officialAlertIds = listOf("ma-1@Toscana"),
      lastCyclePlaceKey = "place-7",
      officialLineages = mapOf(
        "METEOALARM|toscana|rain warning|20619" to OfficialLineageMark(rank = 3, untilMillis = 1_781_604_000_000L, notificationId = 41_234),
        "NWS|urn:A" to OfficialLineageMark(rank = 2, untilMillis = 1_781_600_000_000L),
        "METEOALARM|it009|wind|20619" to OfficialLineageMark(2, 1_781_600_000_000L, null, rankUntilMillis = 1_781_590_000_000L, shown = -77, area = "IT toscana"),
        "METEOALARM|it009|snow|20619" to OfficialLineageMark(2, 1_781_600_000_000L, area = "IT toscana", missedAtMillis = 1_781_580_000_000L, withdrawn = true),
        "METEOALARM|it009|fog|20619" to OfficialLineageMark(2, 1_781_600_000_000L, area = "IT toscana", missedAtMillis = 1_781_580_000_000L, withdrawn = false),
      ),
      officialAlertsUnverified = true,
      summaryBlockedAtMillis = 1_781_517_600_000L,
      nowcastShownWindow = "1-3h",
      nowcastShownUntilMillis = 1_781_521_200_000L,
      rainPlaceKey = "gps",
      rainTrayPlaceKey = "place-7",
      rainElsewhere = mapOf("place-7" to RainMemory(1L, null, true, null, 5L, 6L, 7L, true, WeatherKind.SNOW, OnsetNotice(OnsetWord.HEAVIER, 8L, null)), "gps@43.77,11.25" to RainMemory()),
      rainEndSaid = true,
      rainKind = WeatherKind.THUNDERSTORM,
      rainOnset = OnsetNotice(OnsetWord.POSSIBLE, 1_781_521_200_000L, -1_234_567),
      rainSeenAtMillis = 1_781_521_200_000L,
    )
    val prefs = mutablePreferencesOf()
    prefs.write(ledger)
    val read = prefs.toLedger()
    assertEquals(ledger.officialLineages, read.officialLineages)
    assertEquals(ledger.officialAlertIds, read.officialAlertIds)
    assertEquals("place-7", read.lastCyclePlaceKey)
    assertEquals(ledger, read)
  }

  @Test
  fun `la data dell'ultima pulizia sopravvive, e prima dell'aggiornamento non c'e'`() {
    val prefs = mutablePreferencesOf()
    prefs.write(NotificationLedger(archivesPrunedAtMillis = 1_781_604_000_000L))
    assertEquals(1_781_604_000_000L, prefs.toLedger().archivesPrunedAtMillis)
    prefs.write(NotificationLedger())
    assertEquals(null, prefs.toLedger().archivesPrunedAtMillis)
  }

  @Test
  fun `una riga della versione precedente si legge senza id ereditato e una rovinata si salta`() {
    val prefs = mutablePreferencesOf(
      stringPreferencesKey("ledger_official_lineages") to
        "METEOALARM|liguria|wind warning|20619\t3\t1781604000000\n" +
        "NWS|urn:B\t2\t1781600000000\tnon-un-numero\n" +
        "NWS|urn:C\t2",
    )
    assertEquals(
      mapOf("METEOALARM|liguria|wind warning|20619" to OfficialLineageMark(3, 1_781_604_000_000L)),
      prefs.toLedger().officialLineages,
    )
  }

  @Test
  fun `la pioggia da chiudere resta aperta fra un processo e l'altro`() {
    val prefs = mutablePreferencesOf()
    prefs.write(NotificationLedger(rainOpenAtMillis = 1_781_604_000_000L))
    assertEquals(1_781_604_000_000L, prefs.toLedger().rainOpenAtMillis)
    prefs.write(prefs.toLedger().copy(rainOpenAtMillis = null))
    assertNull(prefs.toLedger().rainOpenAtMillis)
  }

  @Test
  fun `la memoria degli altri posti scritta dalla versione prima si legge ancora`() {
    val prefs = mutablePreferencesOf(stringPreferencesKey("ledger_rain_elsewhere") to "place-7\t1\t-\ttrue\t-\t5\t6\nplace-8\t1\t2\tfalse\t-\t-\t-\t7\ttrue")
    assertEquals(mapOf("place-7" to RainMemory(1L, null, true, null, 5L, 6L), "place-8" to RainMemory(1L, 2L, false, null, null, null, 7L, true)), prefs.toLedger().rainElsewhere)
  }

  @Test
  fun `la massima delle ore rimaste salvata dalla versione prima non fa da confronto`() {
    val prefs = mutablePreferencesOf(doublePreferencesKey("ledger_last_summary_max_temp") to 12.0, longPreferencesKey("ledger_last_summary_max_temp_day") to 20_619L)
    assertNull(prefs.toLedger().lastSummaryMaxTempC)
    prefs.write(prefs.toLedger().copy(lastSummaryMaxTempC = 21.0))
    assertEquals(21.0, prefs.toLedger().lastSummaryMaxTempC!!, 0.0)
  }
}
