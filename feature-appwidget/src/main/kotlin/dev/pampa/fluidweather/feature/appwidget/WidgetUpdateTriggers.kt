package dev.pampa.fluidweather.feature.appwidget

import androidx.glance.appwidget.GlanceAppWidget
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.retryWhen

// Ondata 2c-3 · R1 della review: i trigger del bus dei widget, puri e provati (`WidgetUpdateTriggersTest`).

/**
 * Ogni quanto, al piu', il barometro di qui ridisegna i widget che lo leggono: venti minuti. In sorveglianza arriva un
 * campione al minuto, e una raffica di taratura sono seicento campioni in dieci minuti: senza un passo erano fino a 144
 * ridisegni al giorno di cinque widget. Il verdetto che la pioggia rilegge dallo storico vale comunque mezz'ora
 * ([WidgetVerdicts.MAX_AGE_MILLIS]), e la pressione cambia piano.
 */
internal const val BAROMETER_TICK_MILLIS: Long = 20 * 60_000L

/** Il passo di un campione del barometro: lo stesso per tutti i campioni dentro gli stessi [bucketMillis]. */
internal fun barometerTickBucket(sampleMillis: Long?, bucketMillis: Long = BAROMETER_TICK_MILLIS): Long? =
  sampleMillis?.takeIf { it > 0L && bucketMillis > 0L }?.div(bucketMillis)

/**
 * I passi del barometro che meritano un ridisegno: uno per passo nuovo, e solo se [applies] (il posto del widget e' la
 * posizione del telefono e il telefono ha un barometro). Fuori casa il barometro non entra in nessun widget.
 */
internal fun barometerWidgetTicks(
  samples: Flow<Long?>,
  applies: suspend () -> Boolean,
  bucketMillis: Long = BAROMETER_TICK_MILLIS,
): Flow<Long> = samples
  .map { barometerTickBucket(it, bucketMillis) }
  .filterNotNull()
  .distinctUntilChanged()
  .filter { applies() }

/**
 * Una sorgente del bus che cade (una `SQLiteException` col disco pieno, un DataStore illeggibile, un timeout o una guardia
 * del wipe che lanciano `CancellationException` dentro la sorgente) non chiude il bus e non arriva al processo: si
 * riaggancia dopo un'attesa che raddoppia, da [firstDelayMillis] fino a [maxDelayMillis]. Si ferma solo se e' annullato
 * il collettore (R2-2: come `buildRetryingWipe`). L'attesa torna breve appena la sorgente emette di nuovo (R2-3): un
 * guasto isolato ore dopo una brutta serata non aspetta un quarto d'ora.
 */
internal fun <T> Flow<T>.resilientWidgetTrigger(
  firstDelayMillis: Long = 5_000L,
  maxDelayMillis: Long = 15 * 60_000L,
): Flow<T> = flow {
  var failures = 0
  emitAll(
    this@resilientWidgetTrigger
      .onEach { failures = 0 }
      .retryWhen { _, _ ->
        if (!currentCoroutineContext().isActive) return@retryWhen false
        val factor = 1L shl failures.coerceIn(0, 20)
        failures++
        delay((firstDelayMillis * factor).coerceAtMost(maxDelayMillis))
        true
      },
  )
}

/** Le sorgenti del bus, ognuna protetta per conto suo: una che cade non ferma le altre. */
internal fun widgetRefreshTriggers(vararg sources: Flow<*>?): Flow<Unit> =
  merge(*sources.filterNotNull().map { source -> source.resilientWidgetTrigger().map { } }.toTypedArray())

/** I widget che leggono il barometro di qui: la pioggia (lo fonde) e il barometro. «Adesso» e il widget di oggi no. */
internal fun barometerAppWidgets(): List<GlanceAppWidget> = listOf(
  RainNextHourAppWidget(),
  CompactRainAppWidget(),
  BarometerAppWidget(),
)
