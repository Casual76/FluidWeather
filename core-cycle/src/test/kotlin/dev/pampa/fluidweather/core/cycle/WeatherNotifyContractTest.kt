package dev.pampa.fluidweather.core.cycle

import android.content.Intent
import androidx.core.app.NotificationCompat
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.notify.FluidNotifyImportance
import dev.pampa.fluidweather.core.model.AppNotification
import dev.pampa.fluidweather.core.model.NotificationActionSpec
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.Place
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WeatherNotifyContractTest {

  @Test
  fun channelIdsStayStableAcrossEngineNotifyMigration() {
    assertEquals(
      listOf("nowcast-alert", "precipitation", "official-alerts", "daily-summary"),
      NotificationChannelKind.entries.map { it.id },
    )
  }

  @Test
  fun builtChannelsKeepIdsNonDigestibleAndLocalizedSummaries() {
    val channelsIt = WeatherNotifyChannels.buildChannels(
      language = FluidLanguage.Italian,
      nameFor = { "Nome ${it.id}" },
      descriptionFor = { "Desc ${it.id}" },
    )
    assertEquals(4, channelsIt.size)
    channelsIt.forEach { ch ->
      assertFalse("Canale ${ch.id} non deve finire nel riepilogo dell'engine", ch.digestible)
      assertEquals("Nome ${ch.id}", ch.name)
      assertEquals("Desc ${ch.id}", ch.description)
    }
    val officialIt = channelsIt.first { it.id == NotificationChannelKind.OFFICIAL_ALERTS.id }
    assertEquals("1 allerta ufficiale", officialIt.summary(1))
    assertEquals("3 allerte ufficiali", officialIt.summary(3))

    val channelsEn = WeatherNotifyChannels.buildChannels(
      language = FluidLanguage.English,
      nameFor = { "Name ${it.id}" },
      descriptionFor = { "Desc ${it.id}" },
    )
    val officialEn = channelsEn.first { it.id == NotificationChannelKind.OFFICIAL_ALERTS.id }
    assertEquals("1 official alert", officialEn.summary(1))
    assertEquals("2 official alerts", officialEn.summary(2))
  }

  @Test
  fun importanceAndCategoryMatchEachChannelKind() {
    assertEquals(FluidNotifyImportance.Urgent, WeatherNotifyChannels.importanceFor(NotificationChannelKind.NOWCAST_ALERT))
    assertEquals(FluidNotifyImportance.Normal, WeatherNotifyChannels.importanceFor(NotificationChannelKind.PRECIPITATION))
    assertEquals(FluidNotifyImportance.Urgent, WeatherNotifyChannels.importanceFor(NotificationChannelKind.OFFICIAL_ALERTS))
    assertEquals(FluidNotifyImportance.Normal, WeatherNotifyChannels.importanceFor(NotificationChannelKind.DAILY_SUMMARY))

    assertEquals(NotificationCompat.CATEGORY_ALARM, WeatherNotifyChannels.categoryFor(NotificationChannelKind.NOWCAST_ALERT))
    assertEquals(NotificationCompat.CATEGORY_ALARM, WeatherNotifyChannels.categoryFor(NotificationChannelKind.OFFICIAL_ALERTS))
    assertEquals(NotificationCompat.CATEGORY_STATUS, WeatherNotifyChannels.categoryFor(NotificationChannelKind.PRECIPITATION))
    assertEquals(NotificationCompat.CATEGORY_STATUS, WeatherNotifyChannels.categoryFor(NotificationChannelKind.DAILY_SUMMARY))
  }

  @Test
  fun messageMappingPreservesBigTextDeepLinkAndOfficialAlertThread() {
    val alert = AppNotification(
      channel = NotificationChannelKind.OFFICIAL_ALERTS,
      id = 9001,
      title = "Allerta temporali",
      text = "Breve",
      bigText = "Testo esteso emesso dal servizio meteorologico nazionale senza reinterpretazione.",
    )
    val message = WeatherNotifyChannels.toMessage(alert)
    assertEquals("fw-9001", message.id)
    assertEquals("official-alerts", message.channel)
    assertEquals("Allerta temporali", message.title)
    assertEquals(alert.bigText, message.text)
    assertEquals("official-alerts", message.thread)
    assertEquals("fluidweather://open/home", message.open)
    assertEquals(true, message.urgent)

    val nowcast = AppNotification(
      channel = NotificationChannelKind.NOWCAST_ALERT,
      id = AlertPolicy.NOWCAST_ID,
      title = "Allerta del barometro",
      text = "Pioggia probabile",
      bigText = null,
    )
    val nowcastMessage = WeatherNotifyChannels.toMessage(nowcast)
    assertEquals("fluidweather://open/nowcast", nowcastMessage.open)
    assertEquals("Pioggia probabile", nowcastMessage.text)
    assertNull(nowcastMessage.thread)
  }

  /** Il tasto «Apri radar» ha un indirizzo suo: senza il posto aprirebbe quello rimasto scelto nell'app. */
  @Test
  fun theRadarButtonCarriesThePlaceOfItsAlert() {
    fun keys(placeId: Long?) = WeatherNotifyChannels.toMessage(AppNotification(
      channel = NotificationChannelKind.PRECIPITATION, id = 200, title = "Pioggia in arrivo", text = "",
      openDeepLink = WeatherNotifyChannels.deepLinkFor(NotificationChannelKind.PRECIPITATION, placeId),
      actions = listOf(NotificationActionSpec(NotificationActionKeys.OPEN_RADAR, "Radar", opensApp = true), NotificationActionSpec(NotificationActionKeys.MARK_SEEN, "Visto")),
    )).actions.map { it.key }
    for (placeId in listOf(-42L, Place.GPS_ID)) {
      val (radar, seen) = keys(placeId)
      assertEquals(NotificationActionKeys.OPEN_RADAR, NotificationActionKeys.bare(radar))
      assertEquals(placeId, NotificationActionKeys.placeIn(radar))
      assertEquals(NotificationActionKeys.MARK_SEEN, seen)
    }
    // Un avviso della versione di prima, ancora in tendina.
    assertEquals(NotificationActionKeys.OPEN_RADAR, keys(null).first())
    assertNull(NotificationActionKeys.placeIn(NotificationActionKeys.OPEN_RADAR))
  }

  @Test
  fun deepLinksCoverAllFourNotificationChannels() {
    assertEquals("fluidweather://open/nowcast", WeatherNotifyChannels.deepLinkFor(NotificationChannelKind.NOWCAST_ALERT))
    assertEquals("fluidweather://open/precipitation", WeatherNotifyChannels.deepLinkFor(NotificationChannelKind.PRECIPITATION))
    assertEquals("fluidweather://open/home", WeatherNotifyChannels.deepLinkFor(NotificationChannelKind.OFFICIAL_ALERTS))
    assertEquals("fluidweather://open/daily", WeatherNotifyChannels.deepLinkFor(NotificationChannelKind.DAILY_SUMMARY))
  }

  @Test
  fun cycleBootReceiverMatchesAllRescheduleBroadcasts() {
    assertTrue(CycleBootReceiver.isRescheduleAction(android.app.NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED))
    assertTrue(CycleBootReceiver.isRescheduleAction(android.app.NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED))
    assertTrue(CycleBootReceiver.isRescheduleAction(Intent.ACTION_BOOT_COMPLETED))
    assertTrue(CycleBootReceiver.isRescheduleAction(Intent.ACTION_TIME_CHANGED))
    assertTrue(CycleBootReceiver.isRescheduleAction(Intent.ACTION_TIMEZONE_CHANGED))
    assertTrue(CycleBootReceiver.isRescheduleAction(Intent.ACTION_MY_PACKAGE_REPLACED))
    assertFalse(CycleBootReceiver.isRescheduleAction(Intent.ACTION_BATTERY_LOW))
    assertFalse(CycleBootReceiver.isRescheduleAction(null))
  }
}
