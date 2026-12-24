package dev.pampa.fluidweather.feature.radar

import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import dev.antigravity.fluidengine.map.FluidMapState
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer

/**
 * I nomi dei posti sulla mappa scura. Lo stile `dark` di OpenFreeMap li scrive in grigio 101 con un alone nero mezzo trasparente:
 * calmi sulla mappa nuda, ma sopra la pioggia si confondevano col suo colore (KO 5, Tab S9: Losanna, Carinzia, Zagabria). Qui
 * restano grigi, piu' chiari, con un alone del colore della mappa quasi pieno: sulla mappa nuda non si vede, sopra la pioggia fa
 * da fondo alle lettere.
 */
internal object RadarMapLabels {
  const val INK = 0xFFBCC0C6.toInt()
  const val HALO = 0xF20C0C0C.toInt()

  /** Fin dove arriva l'alone attorno alle lettere, e quanto sfuma, in dp. */
  const val HALO_WIDTH = 1.6f
  const val HALO_BLUR = 0.4f

  /** Le citta', le regioni, i paesi e i mari, che lo stile scuro scrive quasi neri. Solo lui li chiama cosi': quello chiaro resta com'e'. */
  fun isName(layerId: String): Boolean = layerId.startsWith("place_") || layerId == "water_name"

  fun repaint(style: Style) = style.layers.forEach { layer ->
    if (layer is SymbolLayer && isName(layer.id)) layer.setProperties(
      PropertyFactory.textColor(INK),
      PropertyFactory.textHaloColor(HALO),
      PropertyFactory.textHaloWidth(HALO_WIDTH),
      PropertyFactory.textHaloBlur(HALO_BLUR),
    )
  }
}

/**
 * Ritocca i nomi a ogni stile che si carica (il tema che cambia, «Riprova»). L'engine non da' ancora modo di cambiare i colori
 * delle scritte, quindi si passa dalla sua `MapView`; dove non c'e' (il disegno delle prove) non succede niente.
 */
@Composable
internal fun RadarMapLabelsEffect(state: FluidMapState) {
  val root = LocalView.current
  DisposableEffect(root, state.isAttached) {
    val map = if (state.isAttached) root.mapView() else null
    if (map == null) return@DisposableEffect onDispose { }
    val repaint = { map.getMapAsync { it.getStyle(RadarMapLabels::repaint) } }
    val loaded = MapView.OnDidFinishLoadingStyleListener { repaint() }
    map.addOnDidFinishLoadingStyleListener(loaded)
    repaint()
    onDispose { map.removeOnDidFinishLoadingStyleListener(loaded) }
  }
}

private fun View.mapView(): MapView? = when (this) {
  is MapView -> this
  is ViewGroup -> (0 until childCount).firstNotNullOfOrNull { getChildAt(it).mapView() }
  else -> null
}
