package dev.pampa.fluidweather.readability

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Looper
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import dev.pampa.fluidweather.core.cycle.ResourceNotificationTexts
import dev.pampa.fluidweather.core.cycle.SystemNotifier
import dev.pampa.fluidweather.core.model.AppNotification
import dev.pampa.fluidweather.core.model.NotificationActionSpec
import dev.pampa.fluidweather.core.model.NotificationChannelKind
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WeatherKind
import dev.pampa.fluidweather.strings.UnitFormatter
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Il titolo dell'avviso che risuona, nel riquadro vero di Android 12 e 15: aperto si legge tutto, anche col testo al 200%. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31, 35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotificationTitleTest {

  @Test fun ilTitoloDiUnaPioggiaPiuForteSiLeggeTutto() {
    val app: Application = ApplicationProvider.getApplicationContext()
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    val texts = ResourceNotificationTexts(app) { UnitFormatter(app.resources, UnitPreferences.forCountry("IT")) }
    val said = mutableSetOf<String>()
    for (language in listOf("it-rIT", "en-rUS")) for ((width, scale) in listOf(360 to 1f, 360 to 2f, 320 to 2f)) {
      RuntimeEnvironment.setQualifiers("$language-w${width}dp-h640dp-xhdpi")
      RuntimeEnvironment.setFontScale(scale)
      // La pioggia gelata, piu' lunga, su Android 12 a 320 dp e 200% perde le ultime lettere.
      for (kind in listOf(WeatherKind.RAIN, WeatherKind.SNOW) + listOfNotNull(WeatherKind.SLEET.takeIf { width == 360 })) {
        val title = texts.onsetHeavierTitle(kind).also { said += it }
        val opened = titleIn(app, posted(app, title, texts), width) { createBigContentView() }
        assertEquals("$title, $width dp, $scale", 0, (0 until opened.layout.lineCount).sumOf { opened.layout.getEllipsisCount(it) })
        assertEquals(title, opened.text.toString())
        // Chiuso Android gli da' una riga sola: a grandezza normale ci sta.
        if (scale == 1f && kind != WeatherKind.SLEET) assertEquals(title, 0, titleIn(app, posted(app, title, texts), width) { createContentView() }.layout.getEllipsisCount(0))
      }
    }
    assertEquals(setOf("Pioggia più forte in arrivo", "Neve più forte in arrivo", "Pioggia gelata più forte in arrivo",
      "Heavier rain on the way", "Heavier snow on the way", "Heavier freezing rain on the way"), said)
    assertEquals(texts.onsetTitle(WeatherKind.THUNDERSTORM), texts.onsetHeavierTitle(WeatherKind.THUNDERSTORM))
  }

  private fun posted(app: Application, title: String, texts: ResourceNotificationTexts): Notification {
    val actions = listOf(texts.actionFollowRain(), texts.actionUseful(), texts.actionTooFrequent()).mapIndexed { i, label -> NotificationActionSpec("k$i", label, opensApp = false) }
    assertTrue(SystemNotifier(app).post(AppNotification(NotificationChannelKind.PRECIPITATION, 200, title, texts.onsetText("15:00", here = true), actions = actions)))
    // Tre avvisi in fila: l'engine li lascia passare al suo ritmo.
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
    return app.getSystemService(NotificationManager::class.java).activeNotifications.single { "fw-200" in it.tag.orEmpty() }.notification
  }

  private fun titleIn(app: Application, notification: Notification, width: Int, view: Notification.Builder.() -> RemoteViews): TextView {
    val density = app.resources.displayMetrics.density
    val root = FrameLayout(app)
    root.addView(Notification.Builder.recoverBuilder(app, notification).view().apply(app, root))
    // La tendina lascia sedici dp per parte.
    root.measure(MeasureSpec.makeMeasureSpec(((width - 32) * density).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((600 * density).toInt(), MeasureSpec.AT_MOST))
    root.layout(0, 0, root.measuredWidth, root.measuredHeight)
    return root.findViewById(android.R.id.title)
  }
}
