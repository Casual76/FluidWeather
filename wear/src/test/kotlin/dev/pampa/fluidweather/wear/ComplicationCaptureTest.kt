package dev.pampa.fluidweather.wear

import android.content.Context
import android.graphics.*
import android.graphics.drawable.Icon
import androidx.test.core.app.ApplicationProvider
import androidx.wear.watchface.complications.data.*
import androidx.wear.watchface.complications.data.ComplicationType.*
import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.wear.contract.WatchAlertsStatus
import dev.pampa.fluidweather.wear.contract.WatchSeverity
import dev.pampa.fluidweather.wear.contract.WatchWeather
import java.io.File
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Quadrante di prova. Legge testo, tinta della rampa e icone dai dati consegnati ad AndroidX. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "it-rIT")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComplicationCaptureTest {
  private val app = ApplicationProvider.getApplicationContext<Context>()
  private val current = Robolectric.buildService(CurrentComplicationService::class.java).create().get()
  private val rain = Robolectric.buildService(RainComplicationService::class.java).create().get()
  private val alerts = Robolectric.buildService(AlertComplicationService::class.java).create().get()

  @Test fun samples() {
    val slots = listOf(current to SHORT_TEXT, rain to RANGED_VALUE, alerts to SHORT_TEXT)
    fun row(data: WatchWeather, at: Long = now) = slots.map { (service, type) ->
      val timeline = service.timeline(type, data, now)
      val instant = Instant.ofEpochMilli(at)
      timeline.timelineEntries.singleOrNull { instant >= it.validity.start && instant < it.validity.end }
        ?.complicationData ?: timeline.defaultComplicationData
    }
    val heat = alert.copy(event = italianAlertEvents().first(), severity = WatchSeverity.MODERATE)
    val flood = alert.copy(event = "Flash Flood Warning", source = "NWS")
    val dry = place.nowcast!!.copy(percent01 = 0, percent13 = 0, percent36 = 0)
    val night = weather.copy(languageTag = "en-US", units = UnitPreferences.forCountry("US"),
      location = place.copy(current = place.current!!.copy(night = true), nowcast = dry, alerts = listOf(flood)))
    val rows = listOf(
      "Editor" to slots.map { (service, type) -> requireNotNull(service.getPreviewData(type)) },
      "IT · giorno" to row(weather.copy(location = place.copy(alerts = listOf(heat)))),
      "EN · notte" to row(night),
      "Scadenza" to row(weather, now + 3_600_000),
      "NWS · IT" to listOf("Flash Flood Warning", "Severe Thunderstorm Watch", "Red Flag Warning").map {
        row(weather.copy(location = place.copy(alerts = listOf(flood.copy(event = it))))).last()
      },
      "Allerte" to listOf(WatchAlertsStatus.OK, WatchAlertsStatus.OFF, WatchAlertsStatus.NOT_COVERED).map {
        row(weather.copy(location = place.copy(alertsStatus = it))).last()
      },
    )
    val bitmap = Bitmap.createBitmap(800, 200 * rows.size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.BLACK)
    for ((i, row) in rows.withIndex()) {
      val y = 100f + i * 200
      canvas.drawText(row.first, 24f, y + 8f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xffc7c9dc.toInt()
        textSize = 26f
      })
      for ((j, data) in row.second.withIndex()) {
        canvas.save()
        canvas.translate(300f + 200 * j, y)
        canvas.drawSlot(data)
        canvas.restore()
      }
    }
    val file = File(requireNotNull(System.getProperty("wear.complicationCapture")))
    file.parentFile?.mkdirs()
    file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
  }

  private fun Canvas.drawSlot(data: ComplicationData) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xff15161c.toInt() }
    drawCircle(0f, 0f, 88f, paint)
    val text: ComplicationText
    val icon: Icon?
    when (data) {
      is RangedValueComplicationData -> {
        text = requireNotNull(data.text)
        icon = data.monochromaticImage?.image
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 9f
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = 0xff353642.toInt()
        drawCircle(0f, 0f, 83f, paint)
        val fraction = (data.value - data.min) / (data.max - data.min)
        if (fraction > 0) {
          paint.shader = SweepGradient(0f, 0f, requireNotNull(data.colorRamp).colors, floatArrayOf(0f, fraction))
          save()
          rotate(-90f)
          drawArc(-83f, -83f, 83f, 83f, 0f, 360f * fraction, false, paint)
          restore()
        }
      }
      is ShortTextComplicationData -> {
        text = data.text
        icon = data.monochromaticImage?.image
      }
      else -> error(data.type)
    }
    if (icon != null) {
      val drawable = requireNotNull(icon.loadDrawable(app)).mutate()
      drawable.setTint(Color.WHITE)
      drawable.setBounds(-28, -58, 28, -2)
      drawable.draw(this)
    }
    val label = text.getTextAt(app.resources, Instant.EPOCH).toString()
    assertTrue(label.length in 1..7)
    paint.apply {
      shader = null
      style = Paint.Style.FILL
      color = Color.WHITE
      textAlign = Paint.Align.CENTER
      typeface = Typeface.DEFAULT_BOLD
      textSize = 44f
      textSize *= minOf(1f, 130f / measureText(label))
    }
    drawText(label, 0f, (if (icon == null) 0f else 26f) - (paint.ascent() + paint.descent()) / 2f, paint)
  }
}
