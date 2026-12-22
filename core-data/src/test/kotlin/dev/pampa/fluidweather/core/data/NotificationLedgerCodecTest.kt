package dev.pampa.fluidweather.core.data

import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import dev.pampa.fluidweather.core.data.NotificationLedgerStore.Codec.toLedger
import dev.pampa.fluidweather.core.data.NotificationLedgerStore.Codec.write
import dev.pampa.fluidweather.core.model.NotificationLedger
import dev.pampa.fluidweather.core.model.OfficialLineageMark
import org.junit.Assert.assertEquals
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
      ),
    )
    val prefs = mutablePreferencesOf()
    prefs.write(ledger)
    val read = prefs.toLedger()
    assertEquals(ledger.officialLineages, read.officialLineages)
    assertEquals(ledger.officialAlertIds, read.officialAlertIds)
    assertEquals("place-7", read.lastCyclePlaceKey)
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
}
