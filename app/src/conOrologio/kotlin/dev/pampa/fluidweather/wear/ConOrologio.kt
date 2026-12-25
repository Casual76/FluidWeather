package dev.pampa.fluidweather.wear

import android.content.Context
import dev.pampa.fluidweather.AppGraph

/** La build con l'orologio: vedi [PhoneWatch]. */
internal fun phoneWatch(context: Context, graph: AppGraph): PhoneWatch? = WatchPhone(context, graph)
