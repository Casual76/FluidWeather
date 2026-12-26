package dev.pampa.fluidweather.feature.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidGlassBadge
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPortal
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalPresentation
import dev.antigravity.fluidengine.ui.fluid.FluidHairline
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.FluidPressGrip
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.fluidPressable
import dev.antigravity.fluidengine.ui.fluid.icons.Add
import dev.antigravity.fluidengine.ui.fluid.icons.Check
import dev.antigravity.fluidengine.ui.fluid.icons.Close
import dev.antigravity.fluidengine.ui.fluid.icons.CloudUpload
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Home
import dev.antigravity.fluidengine.ui.fluid.icons.LocationOn
import dev.antigravity.fluidengine.ui.fluid.icons.MyLocation
import dev.antigravity.fluidengine.ui.fluid.icons.School
import dev.antigravity.fluidengine.ui.fluid.icons.Search
import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.weather.FetchFailureKind
import dev.pampa.fluidweather.core.weather.failureKindOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import dev.pampa.fluidweather.strings.R
import androidx.compose.ui.res.stringResource

/**
 * La pillola espansa: la stessa capsula di vetro che si apre nel pannello dell'engine
 * ([FluidGlassModalPresentation.Expand]) — la sagoma viaggia dal tasto al pannello con la
 * rifrazione addosso, come il menu' a destra — con dentro l'elenco delle salvate (GPS sempre in
 * testa) e la ricerca. Un tocco su un risultato lo salva e lo seleziona; la X toglie.
 *
 * Non un foglio nero: la localita' non e' una pagina di dettaglio, e' un cambio di scena, e
 * deve restare attaccata al tasto da cui nasce (feedback sul telefono, 2026-09-02).
 */
@Composable
internal fun LocationPane(
  open: Boolean,
  origin: () -> Rect?,
  places: List<Place>,
  selectedId: Long,
  search: suspend (String) -> List<Place>,
  sharedPlaces: HomeSharedPlacesSlot = HomeSharedPlacesSlot(),
  onDismiss: () -> Unit,
  onSelect: (Place) -> Unit,
  onSaveAndSelect: (Place, Long?) -> Unit,
  onRemove: (Place) -> Unit,
) {
  LaunchedEffect(open) {
    if (open) sharedPlaces.onPaneOpened?.invoke()
  }
  FluidGlassModalPortal(
    visible = open,
    onDismissRequest = onDismiss,
    origin = origin,
    presentation = FluidGlassModalPresentation.Expand,
    paneTitle = stringResource(R.string.loc_title),
  ) {
    LocationPaneContent(places, selectedId, search, sharedPlaces, onDismiss, onSelect, onSaveAndSelect, onRemove)
  }
}

/** Perche' la ricerca non mostra niente: per chi guarda sono tre cose diverse. */
private enum class SearchTrouble(val messageRes: Int, val canRetry: Boolean) {
  EMPTY(R.string.loc_search_empty, canRetry = false),
  OFFLINE(R.string.loc_search_offline, canRetry = true),
  FAILED(R.string.loc_search_failed, canRetry = true),
}

/** Quello che sta nel pannello: la ricerca, le salvate e i luoghi comuni. */
@Composable
internal fun LocationPaneContent(
  places: List<Place>,
  selectedId: Long,
  search: suspend (String) -> List<Place>,
  sharedPlaces: HomeSharedPlacesSlot,
  onDismiss: () -> Unit,
  onSelect: (Place) -> Unit,
  onSaveAndSelect: (Place, Long?) -> Unit,
  onRemove: (Place) -> Unit,
) {
  var query by rememberSaveable { mutableStateOf("") }
  var attempt by remember { mutableIntStateOf(0) }
  val term = query
  // I risultati di prima restano, spenti, finche' arrivano quelli nuovi: a toglierli a ogni lettera l'elenco salterebbe.
  var results by remember { mutableStateOf<List<Place>>(emptyList()) }
  var answered by remember { mutableStateOf<String?>(null) }
  val current = answered == term
  var searching by remember(term, attempt) { mutableStateOf(false) }
  var trouble by remember(term, attempt) { mutableStateOf<SearchTrouble?>(null) }

  // Debounce: si cerca quando le dita si fermano, non a ogni lettera.
  LaunchedEffect(term, attempt) {
    if (term.trim().length < 2) {
      results = emptyList()
      answered = null
      return@LaunchedEffect
    }
    delay(350)
    searching = true
    val found = try {
      search(term)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      trouble = if (failureKindOf(error) == FetchFailureKind.NETWORK) SearchTrouble.OFFLINE else SearchTrouble.FAILED
      emptyList()
    }
    results = found
    answered = term
    if (found.isEmpty() && trouble == null) trouble = SearchTrouble.EMPTY
    searching = false
  }

  // Scorre anche il campo: col telefono girato, la tastiera e il testo doppio resta meno spazio di quanto gliene serve, e un
  // campo schiacciato chiude l'app (E-392, fino all'engine 4.1.0).
  Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
    FluidTextField(
      value = query,
      onValueChange = { query = it },
      placeholder = stringResource(R.string.loc_search_hint),
      leading = {
        FluidIcon(
          FluidIcons.Search,
          contentDescription = null,
          tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
          size = 18.dp,
        )
      },
      modifier = Modifier
        .fillMaxWidth()
        .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 6.dp),
    )

    // L'intestazione puo' essere fuori vista se si e' scorso fra le salvate.
    val announcement = when {
      searching -> stringResource(R.string.loc_searching_a11y)
      current && results.isNotEmpty() -> pluralStringResource(R.plurals.loc_results_a11y, results.size, results.size)
      else -> trouble?.let { stringResource(it.messageRes) }
    }
    LazyColumn(Modifier.heightIn(max = 340.dp).semantics {
      if (announcement != null) {
        liveRegion = LiveRegionMode.Polite
        contentDescription = announcement
      }
    }) {
      if (results.isNotEmpty() || searching) {
        item { PaneLabel(if (searching) stringResource(R.string.loc_searching) else stringResource(R.string.loc_results)) }
        items(results, key = { "r${it.id}" }) { place ->
          PlaceRow(
            place = place,
            selected = false,
            enabled = current,
            onRemove = null,
            onClick = {
              if (query == answered) {
                onSaveAndSelect(place, null)
                onDismiss()
              }
            },
          )
        }
      }

      trouble?.let { item { SearchTroubleRow(it, onRetry = { attempt++ }) } }

      item { PaneLabel(stringResource(R.string.loc_saved)) }
      val canShareToPampa = (sharedPlaces.canWrite || sharedPlaces.canRequestWriteAccess) && sharedPlaces.onShareToPampa != null
      items(places, key = { it.id }) { place ->
        val inPampa = isMatchingPampaPlace(place, sharedPlaces.places)
        PlaceRow(
          place = place,
          selected = place.id == selectedId,
          isPampaPlace = inPampa,
          hasNamesake = places.any { !it.isGps && it.id != place.id && it.name.equals(place.name, ignoreCase = true) },
          onShareToPampa = if (!place.isGps && !inPampa && canShareToPampa) {
            { sharedPlaces.onShareToPampa?.invoke(place) }
          } else {
            null
          },
          onRemove = if (place.isGps) null else ({ onRemove(place) }),
          onClick = {
            onSelect(place)
            onDismiss()
          },
        )
      }
      val unsavedShared = filterUnsavedSharedPlaces(sharedPlaces.places, places)
      val showSharedRequest = sharedPlaces.canRequestAccess && sharedPlaces.onRequestAccess != null
      if (query.isBlank() && (unsavedShared.isNotEmpty() || showSharedRequest)) {
        item { PaneLabel(stringResource(R.string.loc_pampa_section)) }
        if (unsavedShared.isNotEmpty()) {
          items(unsavedShared, key = { "pampa_${it.place.id}" }) { shared ->
            SharedPlaceRow(
              shared = shared,
              onClick = {
                val gated = sharedPlaces.onSelectPlace
                if (gated != null) {
                  gated(shared) { verifiedPlace, observedWipeGen ->
                    onSaveAndSelect(verifiedPlace, observedWipeGen)
                    onDismiss()
                  }
                } else {
                  onSaveAndSelect(shared.place, null)
                  onDismiss()
                }
              },
            )
          }
        } else if (showSharedRequest) {
          item(key = "pampa_places_request") {
            SharedPlacesConnectRow(
              onClick = { sharedPlaces.onRequestAccess?.invoke() },
            )
          }
        }
      }
      item { Spacer(Modifier.size(8.dp)) }
    }

    // Con la tastiera aperta il pannello, che nasce dal basso, deve salire sopra di lei: lo
    // spazio in coda e' esattamente l'altezza della tastiera, cosi' l'elenco resta visibile.
    Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.ime))
  }
}

@Composable
private fun SearchTroubleRow(trouble: SearchTrouble, onRetry: () -> Unit) {
  Column(
    Modifier
      .fillMaxWidth()
      .then(if (trouble.canRetry) Modifier.fluidPressable(onClick = onRetry, role = Role.Button, grip = FluidPressGrip.YieldsToScroll) else Modifier)
      // L'annuncio lo fa l'elenco: questa riga puo' essere fuori vista.
      .semantics(mergeDescendants = true) {}
      .padding(horizontal = 16.dp, vertical = 10.dp),
  ) {
    Text(
      stringResource(trouble.messageRes),
      style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
    )
    if (trouble.canRetry) {
      Text(
        stringResource(R.string.common_retry),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(top = 6.dp),
      )
    }
  }
}

@Composable
private fun PaneLabel(text: String) {
  Text(
    text = text.uppercase(),
    style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
  )
}

@Composable
private fun PlaceRow(
  place: Place,
  selected: Boolean,
  onRemove: (() -> Unit)?,
  onClick: () -> Unit,
  isPampaPlace: Boolean = false,
  hasNamesake: Boolean = false,
  enabled: Boolean = true,
  onShareToPampa: (() -> Unit)? = null,
) {
  val onSurface = MaterialTheme.colorScheme.onSurface
  val actionName = place.region?.takeIf { hasNamesake && it.isNotBlank() }?.let { "${place.name}, $it" } ?: place.name
  val hasTrailingAction = onRemove != null || onShareToPampa != null
  Column {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = 48.dp)
        .alpha(if (enabled) 1f else 0.45f)
        .fluidPressable(onClick = onClick, enabled = enabled, role = Role.Button, grip = FluidPressGrip.YieldsToScroll)
        .padding(start = 16.dp, end = if (hasTrailingAction) 4.dp else 16.dp, top = 6.dp, bottom = 6.dp),
    ) {
      if (place.isGps) {
        FluidIcon(
          FluidIcons.MyLocation,
          contentDescription = null,
          tint = onSurface.copy(alpha = 0.7f),
          size = 18.dp,
        )
        Spacer(Modifier.width(12.dp))
      }
      Column(Modifier.weight(1f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
          Text(
            text = if (place.isGps) stringResource(R.string.place_my_location) else place.name,
            style = MaterialTheme.typography.bodyLarge,
            color = onSurface,
            modifier = Modifier.weight(1f, fill = false),
          )
          if (isPampaPlace) {
            Spacer(Modifier.width(6.dp))
            FluidGlassBadge(
              text = stringResource(R.string.loc_pampa_badge),
              color = MaterialTheme.colorScheme.primary,
            )
          }
        }
        if (place.region != null) {
          Text(
            place.region!!,
            style = MaterialTheme.typography.bodySmall,
            color = onSurface.copy(alpha = 0.75f),
          )
        }
      }
      if (selected) {
        FluidIcon(
          FluidIcons.Check,
          contentDescription = stringResource(R.string.common_selected),
          tint = MaterialTheme.colorScheme.primary,
          size = 18.dp,
        )
      }
      if (onShareToPampa != null) {
        Box(
          modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .fluidPressable(onClick = onShareToPampa, role = Role.Button, grip = FluidPressGrip.YieldsToScroll),
          contentAlignment = Alignment.Center,
        ) {
          FluidIcon(
            FluidIcons.CloudUpload,
            contentDescription = stringResource(R.string.loc_pampa_save_action, actionName),
            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
            size = 18.dp,
          )
        }
      }
      if (onRemove != null) {
        Box(
          modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .fluidPressable(onClick = onRemove, role = Role.Button, grip = FluidPressGrip.YieldsToScroll),
          contentAlignment = Alignment.Center,
        ) {
          FluidIcon(
            FluidIcons.Close,
            contentDescription = stringResource(R.string.loc_remove_action, actionName),
            tint = onSurface.copy(alpha = 0.6f),
            size = 18.dp,
          )
        }
      }
    }
    FluidHairline(startInset = 16.dp)
  }
}

@Composable
private fun SharedPlaceRow(
  shared: HomeSharedPlace,
  onClick: () -> Unit,
) {
  val onSurface = MaterialTheme.colorScheme.onSurface
  val icon = when (shared.kind) {
    "home" -> FluidIcons.Home
    "school" -> FluidIcons.School
    else -> FluidIcons.LocationOn
  }
  val kindLabel = when (shared.kind) {
    "home" -> stringResource(R.string.loc_pampa_kind_home)
    "work" -> stringResource(R.string.loc_pampa_kind_work)
    "school" -> stringResource(R.string.loc_pampa_kind_school)
    else -> stringResource(R.string.loc_pampa_kind_other)
  }
  val subtitle = listOfNotNull(
    kindLabel.takeUnless { it.equals(shared.place.name.trim(), ignoreCase = true) },
    shared.subtitle?.takeIf { it.isNotBlank() } ?: shared.place.region?.takeIf { it.isNotBlank() },
  ).joinToString(" · ")
  Column {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = 48.dp)
        .fluidPressable(onClick = onClick, role = Role.Button, grip = FluidPressGrip.YieldsToScroll)
        .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
      FluidIcon(
        icon,
        contentDescription = null,
        tint = onSurface.copy(alpha = 0.7f),
        size = 18.dp,
      )
      Spacer(Modifier.width(12.dp))
      Column(Modifier.weight(1f)) {
        Text(shared.place.name, style = MaterialTheme.typography.bodyLarge, color = onSurface)
        if (subtitle.isNotEmpty()) {
          Text(
            subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = onSurface.copy(alpha = 0.75f),
          )
        }
      }
      FluidIcon(
        FluidIcons.Add,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        size = 18.dp,
      )
    }
    FluidHairline(startInset = 16.dp)
  }
}

@Composable
private fun SharedPlacesConnectRow(onClick: () -> Unit) {
  val onSurface = MaterialTheme.colorScheme.onSurface
  Column {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      modifier = Modifier
        .fillMaxWidth()
        .defaultMinSize(minHeight = 48.dp)
        .fluidPressable(onClick = onClick, role = Role.Button, grip = FluidPressGrip.YieldsToScroll)
        .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
      FluidIcon(
        FluidIcons.Home,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.primary,
        size = 18.dp,
      )
      Spacer(Modifier.width(12.dp))
      Column(Modifier.weight(1f)) {
        Text(
          stringResource(R.string.loc_pampa_connect_title),
          style = MaterialTheme.typography.bodyLarge,
          color = onSurface,
        )
        Text(
          stringResource(R.string.loc_pampa_connect_desc),
          style = MaterialTheme.typography.bodySmall,
          color = onSurface.copy(alpha = 0.75f),
        )
      }
    }
    FluidHairline(startInset = 16.dp)
  }
}
