package dev.pampa.fluidweather.wear

import android.content.Context
import android.graphics.drawable.Icon
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.os.asOutcomeReceiver
import androidx.wear.watchface.complications.data.ComplicationType.RANGED_VALUE
import androidx.wear.watchface.complications.data.ComplicationType.SHORT_TEXT
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import com.google.wear.Sdk
import com.google.wear.services.complications.ActiveComplicationConfig
import com.google.wear.services.complications.ComplicationData
import com.google.wear.services.complications.ComplicationsManager
import com.google.wear.services.complications.PlainComplicationText
import dev.antigravity.fluidengine.wear.tiles.FluidComplications
import dev.pampa.fluidweather.wear.contract.WatchComplicationSpec.Companion.ALERT_KEY
import dev.pampa.fluidweather.wear.contract.WatchComplicationSpec.Companion.CURRENT_KEY
import dev.pampa.fluidweather.wear.contract.WatchComplicationSpec.Companion.RAIN_KEY
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine

// ComplicationSlotConfig usa i codici di filo, non gli ordinali di ComplicationType.
internal const val ShortTextType = 3
internal const val RangedValueType = 5

private val sending = Any()

/**
 * Su Wear OS 6 AndroidX aggiorna dentro una coroutine senza protezione e senza un Job: se il gestore di
 * sistema rifiuta, cade l'app. Qui si attendono tutte le risposte e un rifiuto arriva a chi ha chiesto.
 */
@RequiresApi(36)
internal suspend fun updateWearSlots(context: Context, store: WeatherStore) = coroutineScope {
  val manager = Sdk.getWearManager(context, ComplicationsManager::class.java)
  val executor = Dispatchers.IO.asExecutor()
  val seen = store.slotChanges()
  val active = suspendCancellableCoroutine<List<ActiveComplicationConfig>> {
    manager.getActiveComplicationConfigsAsync(executor, it.asOutcomeReceiver())
  }
  val results = active.map { it.config }.mapNotNull { slot ->
    val key = when (slot.providerComponent?.className) {
      CurrentComplicationService::class.java.name -> CURRENT_KEY
      RainComplicationService::class.java.name -> RAIN_KEY
      AlertComplicationService::class.java.name -> ALERT_KEY
      else -> return@mapNotNull null
    }
    val type = when {
      slot.dataType == ShortTextType -> SHORT_TEXT
      slot.dataType == RangedValueType && key == RAIN_KEY -> RANGED_VALUE
      else -> return@mapNotNull null
    }
    store.confirmActive(key, slot.id, seen)
    // Uno spazio rifiutato non ferma gli altri.
    async {
      runCatching {
        suspendCancellableCoroutine<Void?> {
          // Fra due ridisegni vicini l'ultimo a leggere il meteo è anche l'ultimo a spedirlo.
          synchronized(sending) {
            val timeline = context.weatherTimeline(key, type, store.weather.value, System.currentTimeMillis())
            manager.updateComplication(slot.id, timeline.toWearData(context, slot.dataType), executor, it.asOutcomeReceiver())
          }
        }
      }
    }
  }.awaitAll()
  Log.i("FluidWeather", "Quadrante: ${results.count { it.isSuccess }} spazi aggiornati su ${results.size}")
  results.forEach { it.getOrThrow() }
}

@RequiresApi(36)
private fun WeatherTimeline.toWearData(context: Context, type: Int): ComplicationData {
  fun Content.builder() = ComplicationData.Builder(type)
    .setShortText(PlainComplicationText(value))
    .setContentDescription(PlainComplicationText(speech))
    .setTapAction(tap)
    .apply {
      icon?.let { setIcon(Icon.createWithResource(context, it)) }
      if (type == RangedValueType) {
        setRangedMinValue(0f)
        setRangedMaxValue(100f)
        setRangedValue(percent?.toFloat() ?: 0f)
        if (percent != null) setRangedValueType(RangedValueComplicationData.TYPE_PERCENTAGE)
        val ramp = FluidComplications.accentRamp()
        setColorRamp(ramp.colors)
        setColorRampInterpolated(ramp.interpolated)
      }
    }
  return fallback.builder().setTimelineEntries(entries.map { (interval, content) ->
    content.builder().setTimelineStartEpochSecond(interval.start.epochSecond)
      .setTimelineEndEpochSecond(interval.end.epochSecond).build()
  }).build()
}
