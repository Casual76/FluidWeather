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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

// ComplicationSlotConfig usa i codici di filo, non gli ordinali di ComplicationType.
internal const val ShortTextType = 3
internal const val RangedValueType = 5

/** Su Wear OS 6 AndroidX avvia una coroutine senza restituire un Job. Il receiver deve
 * poter attendere il completamento di tutte le chiamate al gestore di sistema. */
@RequiresApi(36)
internal suspend fun updateWearSlots(context: Context, store: WeatherStore) = coroutineScope {
  val manager = Sdk.getWearManager(context, ComplicationsManager::class.java)
  val executor = Dispatchers.IO.asExecutor()
  val active = suspendCancellableCoroutine<List<ActiveComplicationConfig>> {
    manager.getActiveComplicationConfigsAsync(executor, it.asOutcomeReceiver())
  }
  for (slot in active.map { it.config }) {
    val key = when (slot.providerComponent?.className) {
      CurrentComplicationService::class.java.name -> CURRENT_KEY
      RainComplicationService::class.java.name -> RAIN_KEY
      AlertComplicationService::class.java.name -> ALERT_KEY
      else -> continue
    }
    val type = when {
      slot.dataType == ShortTextType -> SHORT_TEXT
      slot.dataType == RangedValueType && key == RAIN_KEY -> RANGED_VALUE
      else -> continue
    }
    store.setActive(key, slot.id, true, fromRequest = true)
    launch {
      try {
        val timeline = context.weatherTimeline(key, type, store.weather.value, System.currentTimeMillis())
        val data = timeline.toWearData(context, slot.dataType)
        suspendCancellableCoroutine<Void?> {
          manager.updateComplication(slot.id, data, executor, it.asOutcomeReceiver())
        }
      } catch (failure: Exception) {
        ensureActive()
        Log.w("FluidWeather", "Aggiornamento dello spazio non riuscito", failure)
      }
    }
  }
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
