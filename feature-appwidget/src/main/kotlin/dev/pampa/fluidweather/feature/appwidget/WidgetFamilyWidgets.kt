package dev.pampa.fluidweather.feature.appwidget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.LocalSize
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.provideContent
import kotlin.math.ceil
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Ondata 2c-3 · Le taglie responsive dei widget nuovi. Poche per widget, e non per pigrizia: con `SizeMode.Responsive`
 * tutte le taglie viaggiano insieme nello stesso aggiornamento, e ognuna porta il suo cielo dipinto.
 */
internal object WidgetFamilySizes {
  /** La cella 1×1 piu' piccola (la formula di Android: 70 × celle − 30). */
  val Tiny = DpSize(40.dp, 40.dp)

  /** La 1×1 dei launcher veri (Pixel, One UI), abbastanza alta per due righe. */
  val Cell = DpSize(57.dp, 60.dp)

  /** La 2×1. */
  val Strip = DpSize(110.dp, 40.dp)

  /** La 2×1 alta (un launcher con celle alte, o allargata a due righe). */
  val StripTall = DpSize(110.dp, 64.dp)

  /** La 2×1 di quasi tutti i telefoni: qui il testo doppio ha posto per le parole intere. */
  val StripBroad = DpSize(150.dp, 62.dp)

  /** La 2×2. */
  val Square = DpSize(110.dp, 110.dp)

  /** La 2×2 di quasi tutti i telefoni. */
  val SquareBroad = DpSize(150.dp, 110.dp)

  /** La 4×2. */
  val Wide = DpSize(250.dp, 110.dp)

  /** La 4×3 e oltre. */
  val WideTall = DpSize(250.dp, 180.dp)

  val Rain: Set<DpSize> = setOf(Square, SquareBroad, Wide, WideTall)
  val Barometer: Set<DpSize> = setOf(Square, Wide)
  val Now: Set<DpSize> = setOf(Tiny, Cell, Strip)
  val RainAnswer: Set<DpSize> = setOf(Tiny, Strip, StripTall, StripBroad)

  /**
   * La taglia che il launcher sceglie per [actual] fra [set]: la stessa regola di AOSP e Glance 1.1.1 del widget di oggi
   * ([AppWidgetSizes.responsiveBucketFor]), qui per un insieme qualsiasi. Serve alla vetrina per mostrare quello che il
   * launcher mostrera'.
   */
  fun bucketFor(actual: DpSize, set: Set<DpSize>): DpSize {
    val maxW = ceil(actual.width.value) + 1f
    val maxH = ceil(actual.height.value) + 1f
    val fitting = set.filter { it.width.value < maxW && it.height.value < maxH }
    return fitting.minWithOrNull(
      compareBy<DpSize> { candidate ->
        hypot(
          (actual.width.value - candidate.width.value).toDouble(),
          (actual.height.value - candidate.height.value).toDouble(),
        )
      }.thenByDescending { it.width.value * it.height.value },
    ) ?: set.minBy { it.width.value * it.height.value }
  }

  /** Le taglie del cielo dipinto che servono a un insieme di taglie responsive. */
  fun tiersOf(set: Set<DpSize>): Set<AppWidgetTier> = set.map(::tierFor).toSet()
}

/**
 * La base dei widget nuovi: la stessa sessione del widget di oggi. Lo stato vive in uno `StateFlow` osservato dentro
 * `provideContent`, e [AppWidgetRefreshBus] lo ricostruisce quando cambiano dati, stile, tema, accento o unita'
 * (`installAppWidgetUpdates`): una sessione Glance 1.1.1 ancora aperta si ridisegna subito.
 */
internal abstract class WidgetFamilyAppWidget : GlanceAppWidget() {

  abstract val sizes: Set<DpSize>

  /**
   * Il widget legge il barometro di qui (la pioggia lo fonde, il barometro lo mostra): allora si ridisegna anche al passo
   * del barometro ([AppWidgetRefreshBus.barometerRevision]), che gli altri widget non vedono.
   */
  open val followsBarometer: Boolean get() = false

  override val sizeMode: SizeMode get() = SizeMode.Responsive(sizes)

  @Composable
  abstract fun Content(bundle: WidgetFamilyBundle, layoutSize: DpSize)

  override suspend fun provideGlance(context: Context, id: GlanceId) {
    val runtime = context.appWidgetRuntime()
    val tiers = WidgetFamilySizes.tiersOf(sizes)
    // Le due revisioni vengono dallo stesso contatore: il massimo cresce quando cresce una delle due.
    val revisions: Flow<Long> = if (followsBarometer) {
      combine(AppWidgetRefreshBus.revision, AppWidgetRefreshBus.barometerRevision) { data, barometer -> maxOf(data, barometer) }
    } else {
      AppWidgetRefreshBus.revision
    }
    val startRevision = if (followsBarometer) {
      maxOf(AppWidgetRefreshBus.revision.value, AppWidgetRefreshBus.barometerRevision.value)
    } else {
      AppWidgetRefreshBus.revision.value
    }
    val initial = buildRetryingWipe { buildWidgetFamilyBundle(context, runtime, id.toString(), tiers) }
      ?: emptyWidgetFamilyBundle(context, runtime, tiers)
    val state = MutableStateFlow(initial)
    coroutineScope {
      val updater = launch(Dispatchers.Default) {
        collectWidgetRevisions(
          revisions = revisions,
          startRevision = startRevision,
          build = { buildWidgetFamilyBundle(context, runtime, id.toString(), tiers) },
          onBundle = { state.value = it },
        )
      }
      try {
        provideContent {
          val bundle by state.collectAsState()
          Content(bundle, LocalSize.current)
        }
      } finally {
        updater.cancel()
      }
    }
  }
}

/** «Pioggia prossima ora». */
internal class RainNextHourAppWidget : WidgetFamilyAppWidget() {
  override val sizes: Set<DpSize> = WidgetFamilySizes.Rain
  override val followsBarometer: Boolean get() = true

  @Composable
  override fun Content(bundle: WidgetFamilyBundle, layoutSize: DpSize) = RainNextHourContent(bundle, layoutSize)
}

/** «Barometro». */
internal class BarometerAppWidget : WidgetFamilyAppWidget() {
  override val sizes: Set<DpSize> = WidgetFamilySizes.Barometer
  override val followsBarometer: Boolean get() = true

  @Composable
  override fun Content(bundle: WidgetFamilyBundle, layoutSize: DpSize) = BarometerContent(bundle, layoutSize)
}

/** «Adesso» (1×1). */
internal class CompactNowAppWidget : WidgetFamilyAppWidget() {
  override val sizes: Set<DpSize> = WidgetFamilySizes.Now

  @Composable
  override fun Content(bundle: WidgetFamilyBundle, layoutSize: DpSize) = CompactNowContent(bundle, layoutSize)
}

/** «Pioggia sì/no» (2×1). */
internal class CompactRainAppWidget : WidgetFamilyAppWidget() {
  override val sizes: Set<DpSize> = WidgetFamilySizes.RainAnswer
  override val followsBarometer: Boolean get() = true

  @Composable
  override fun Content(bundle: WidgetFamilyBundle, layoutSize: DpSize) = CompactRainContent(bundle, layoutSize)
}

/** I ricevitori che il sistema istanzia: uno per widget, dichiarati nel manifest con il loro `appwidget-provider`. */
class RainNextHourAppWidgetReceiver : GlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = RainNextHourAppWidget()
}

class BarometerAppWidgetReceiver : GlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = BarometerAppWidget()
}

class CompactNowAppWidgetReceiver : GlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = CompactNowAppWidget()
}

class CompactRainAppWidgetReceiver : GlanceAppWidgetReceiver() {
  override val glanceAppWidget: GlanceAppWidget = CompactRainAppWidget()
}

/** Tutti i widget dell'app, quello di oggi compreso: chi aggiorna li aggiorna tutti. */
internal fun allAppWidgets(): List<GlanceAppWidget> = listOf(
  FluidWeatherAppWidget(),
  RainNextHourAppWidget(),
  BarometerAppWidget(),
  CompactNowAppWidget(),
  CompactRainAppWidget(),
)
