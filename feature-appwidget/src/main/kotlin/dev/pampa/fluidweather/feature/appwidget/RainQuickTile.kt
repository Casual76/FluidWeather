package dev.pampa.fluidweather.feature.appwidget

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.res.Resources
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.widget.FluidQuickTileCard
import dev.antigravity.fluidengine.widget.FluidQuickTileOffer
import dev.pampa.fluidweather.core.ui.AppDeepLink
import dev.pampa.fluidweather.core.ui.AppDestination
import dev.pampa.fluidweather.core.ui.HomeWidget
import dev.pampa.fluidweather.strings.R
import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.pampa.fluidweather.feature.appwidget.R as WidgetR

// Ondata 2c-3 · Il riquadro «Pioggia» delle Impostazioni rapide. L'app non ne aveva uno: e' il minimo che serve alla
// scheda di FluidQuickTileCard, e dice la stessa cosa del widget «Pioggia sì/no» (la stessa timeline della Home, solo
// dalla cache). Tocco: si apre la Home.

/** Cosa scrive il riquadro, gia' deciso: titolo, sottotitolo (da Android 10), acceso o spento, la frase per TalkBack. */
data class RainTileContent(
  val label: String,
  val subtitle: String?,
  val active: Boolean,
  val spoken: String,
)

/** Il riquadro dal modello «sì/no»: acceso solo quando la pioggia c'e' o arriva, cosi' lo si vede a colpo d'occhio. */
object RainTileContents {
  fun of(
    resources: Resources,
    model: CompactRainModel,
    zone: ZoneId,
    locale: Locale,
    sdk: Int = Build.VERSION.SDK_INT,
    /** Gli orari sono nel fuso del telefono: TalkBack lo dice, come la Home. */
    zoneFallback: Boolean = false,
  ): RainTileContent {
    val title = resources.getString(R.string.rain_tile_label)
    // Le frasi del 2×1. Accanto al titolo «Pioggia» quella che non lo ripete («Probabile dalle 14:35»); da sola quella intera.
    val titled = sdk >= Build.VERSION_CODES.Q
    val line = if (model.answer == RainAnswer.UNKNOWN) {
      resources.getString(R.string.rain_tile_open_app)
    } else {
      val phrases = model.answerLine.phrases(resources, zone, locale)
      ((if (titled) phrases.firstOrNull { it.drop != null } else null) ?: phrases.first()).text.replace(NBSP, ' ')
    }
    val age = model.ageMinutes?.takeIf { model.stale }?.let { widgetAgeText(resources, it) }
    val detail = listOfNotNull(line, age).joinToString(" · ")
    val note = if (zoneFallback && model.answer != RainAnswer.UNKNOWN) resources.getString(R.string.home_rain_zone_fallback, zone.id) else null
    val spoken = listOfNotNull(title, line, note, age?.let { resources.getString(R.string.widget_age_a11y, it) }).joinToString(". ")
    // Il sottotitolo arriva con Android 10: prima la risposta prende il posto del titolo, che e' gia' l'icona.
    return if (titled) {
      RainTileContent(title, detail, model.answer == RainAnswer.YES, spoken)
    } else {
      RainTileContent(detail, null, model.answer == RainAnswer.YES, spoken)
    }
  }
}

/** Quello che il riquadro ha letto dalla cache. */
private data class TileRead(val model: CompactRainModel, val zone: ZoneId, val placeId: Long?, val zoneFallback: Boolean)

/**
 * Il `TileService` del riquadro: non e' «attivo», quindi Android lo sveglia quando la tendina si apre ([onStartListening])
 * e lui legge la cache in sottofondo, come i widget. Se il processo non ha l'app pronta, resta «Apri l'app».
 */
class RainQuickTileService : TileService() {

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var reading: Job? = null
  private var placeId: Long? = null

  override fun onStartListening() {
    super.onStartListening()
    val runtime = applicationContext as? AppWidgetRuntime ?: return
    reading?.cancel()
    reading = scope.launch {
      val now = System.currentTimeMillis()
      val result = withContext(Dispatchers.IO) {
        widgetLocalRead {
          val inputs = readWidgetFamilyInputs(runtime, now)
          TileRead(WidgetFamily.models(inputs).first.compactRain, inputs.zone, inputs.placeId, inputs.zoneFallback && inputs.snapshot != null)
        }
      }
      val read = result ?: TileRead(
        RainWidgetModels.compact(null, RainForecastHint.None, dev.pampa.fluidweather.core.model.BriefRainHeadline.UNAVAILABLE, null, now),
        ZoneId.systemDefault(),
        null,
        false,
      )
      placeId = read.placeId
      render(RainTileContents.of(resources, read.model, read.zone, resources.configuration.locales[0], zoneFallback = read.zoneFallback))
    }
  }

  override fun onStopListening() {
    reading?.cancel()
    reading = null
    super.onStopListening()
  }

  override fun onDestroy() {
    scope.cancel()
    super.onDestroy()
  }

  private fun render(content: RainTileContent) {
    val tile = qsTile ?: return
    tile.label = content.label
    tile.state = if (content.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
    tile.contentDescription = content.spoken
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = content.subtitle
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) tile.stateDescription = content.subtitle ?: content.label
    tile.updateTile()
  }

  override fun onClick() {
    super.onClick()
    if (isLocked) unlockAndRun { openApp() } else openApp()
  }

  private fun openApp() {
    val runtime = applicationContext as? AppWidgetRuntime ?: return
    val intent = Intent(Intent.ACTION_VIEW)
      .setComponent(runtime.mainActivity)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
      // Come i widget della pioggia: la pagina della pioggia, sul posto che il riquadro ha letto.
      .setData(AppDeepLink.uri(AppDestination.Widget(HomeWidget.PRECIPITATION, placeId)))
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      // Da Android 14 si apre solo con un PendingIntent: la versione con l'Intent lancia.
      startActivityAndCollapse(
        PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
      )
    } else {
      @Suppress("DEPRECATION")
      startActivityAndCollapse(intent)
    }
  }
}

/**
 * La scheda «Aggiungi alle Impostazioni rapide» del riquadro «Pioggia», per la pagina delle Impostazioni dell'app (mai
 * nella vetrina dei widget: scelta di Alessio del 26/11/2026). Il resto (esito, Android prima del 13, la strada a mano)
 * lo fa [FluidQuickTileCard] dell'engine.
 */
@Composable
fun RainQuickTileCard(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val label = stringResource(R.string.rain_tile_label)
  val description = stringResource(R.string.rain_tile_description)
  val offer = remember(context, label, description) {
    FluidQuickTileOffer(
      service = ComponentName(context, RainQuickTileService::class.java),
      label = label,
      description = description,
      icon = WidgetR.drawable.ic_tile_rain,
    )
  }
  FluidQuickTileCard(offer = offer, modifier = modifier)
}
