package dev.pampa.fluidweather.core.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.antigravity.fluidengine.foundation.FluidFirstUseMemory
import dev.antigravity.fluidengine.ui.fluid.LocalFluidFirstUseMemory
import dev.pampa.fluidweather.strings.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Quanto Android ci lascia sapere dove sei. */
data class LocationAccess(
  /** Precisa o approssimativa: per il meteo vanno bene tutte e due. */
  val granted: Boolean,
  val precise: Boolean,
  /** Anche ad app chiusa. Prima di Android 10 va insieme alla posizione normale. */
  val always: Boolean,
) {
  companion object {
    fun read(context: Context): LocationAccess {
      fun has(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
      val precise = has(Manifest.permission.ACCESS_FINE_LOCATION)
      val granted = precise || has(Manifest.permission.ACCESS_COARSE_LOCATION)
      val always = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || has(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
      return LocationAccess(granted, precise, granted && always)
    }
  }
}

/** Le tre domande, sempre una alla volta: chieste insieme, da Android 11 il sistema le ignora tutte. */
private enum class LocationQuestion(val permission: String) {
  WHILE_OPEN(Manifest.permission.ACCESS_FINE_LOCATION),
  PRECISE(Manifest.permission.ACCESS_FINE_LOCATION),
  @Suppress("InlinedApi")
  ALWAYS(Manifest.permission.ACCESS_BACKGROUND_LOCATION),
  ;

  val refusedKey = "permission.location.${name.lowercase()}.refused"

  fun answeredBy(access: LocationAccess): Boolean = when (this) {
    WHILE_OPEN -> access.granted
    PRECISE -> access.precise
    ALWAYS -> access.always
  }

  /** Precisa e approssimativa insieme: la sola precisa, da Android 12, il sistema puo' ignorarla. */
  fun permissions(): Array<String> =
    if (this == ALWAYS) arrayOf(permission) else arrayOf(permission, Manifest.permission.ACCESS_COARSE_LOCATION)
}

/** La posizione chiesta un passo alla volta. Dopo un rifiuto definitivo gli stessi tasti aprono le impostazioni dell'app. */
@Stable
class LocationAccessState internal constructor(
  private val context: Context,
  private val memory: FluidFirstUseMemory,
  private val scope: CoroutineScope,
) {
  var access by mutableStateOf(LocationAccess.read(context))
    private set
  private var refused by mutableStateOf(emptySet<LocationQuestion>())
  /** La domanda e' gia' tornata una volta senza risposta; vale anche fra una visita e l'altra. */
  private var closedOnce = false
  internal var launch: (Array<String>) -> Unit = {}

  /** Falso quando Android non mostra piu' la domanda: resta la pagina dell'app nelle impostazioni. */
  val canAsk: Boolean get() = canAsk(LocationQuestion.WHILE_OPEN)

  fun request() = ask(LocationQuestion.WHILE_OPEN)

  fun requestPrecise() = ask(LocationQuestion.PRECISE)

  /** «Consenti sempre»: a parte, e solo dopo la posizione normale. Da Android 11 apre la pagina di sistema. */
  fun requestAlways() = ask(LocationQuestion.ALWAYS)

  internal fun refresh() {
    access = LocationAccess.read(context)
  }

  internal suspend fun load() {
    refused = refused + LocationQuestion.entries.filter { remembers(it.refusedKey) }
    closedOnce = closedOnce || remembers(CLOSED_KEY)
  }

  private suspend fun remembers(key: String) = runCatching { memory.read(key) }.getOrNull() != null

  private fun remember(key: String) = scope.launch { runCatching { memory.write(key, "1") } }

  private fun canExplain(question: LocationQuestion): Boolean =
    context.findActivity()?.shouldShowRequestPermissionRationale(question.permission) == true

  private fun canAsk(question: LocationQuestion) = question !in refused || canExplain(question)

  private var asking: LocationQuestion? = null
  private var couldExplain = false

  private fun ask(question: LocationQuestion) {
    if (!canAsk(question)) return BackgroundAccessIntents.openAppDetails(context)
    asking = question
    couldExplain = canExplain(question)
    launch(question.permissions())
  }

  internal fun onAnswer(results: Map<String, Boolean>) {
    refresh()
    val question = asking ?: return
    asking = null
    // Vuota vuol dire richiesta interrotta, non un no.
    if (results.isEmpty() || question.answeredBy(access)) return
    // Ne' un si' ne' un no: la domanda chiusa senza scegliere, che Android mostrera' ancora, oppure un rifiuto definitivo
    // di prima, a cui risponde senza mostrare niente. La seconda volta e' un no, e il tocco non deve cadere nel vuoto.
    val mute = question == LocationQuestion.WHILE_OPEN && !couldExplain && !canExplain(question)
    if (mute && !closedOnce) {
      closedOnce = true
      remember(CLOSED_KEY)
      return
    }
    refused = refused + question
    remember(question.refusedKey)
    if (mute) BackgroundAccessIntents.openAppDetails(context)
  }
}

@Composable
fun rememberLocationAccess(): LocationAccessState {
  val context = LocalContext.current
  val memory = LocalFluidFirstUseMemory.current
  val scope = rememberCoroutineScope()
  val state = remember(context, memory) { LocationAccessState(context, memory, scope) }
  val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions(), state::onAnswer)
  state.launch = { launcher.launch(it) }
  LaunchedEffect(state) { state.load() }
  LifecycleResumeEffect(state) {
    state.refresh()
    onPauseOrDispose { }
  }
  return state
}

/** Come si chiama l'opzione da scegliere: da Android 11 la dice il sistema, nella lingua del telefono. */
@Composable
fun alwaysLocationLabel(): String {
  val context = LocalContext.current
  val system = remember(context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) null
    else runCatching { context.packageManager.backgroundPermissionOptionLabel.toString() }.getOrNull()
  }
  return system?.takeIf { it.isNotBlank() } ?: stringResource(R.string.location_always_option)
}

/**
 * A chi parlano i testi sulla posizione: senza una localita' salvata non c'e' un ripiego, gli avvisi si fermano e basta;
 * e chi non ha il barometro non deve sentirne parlare.
 */
data class LocationFacts(val savedPlace: Boolean = false, val barometer: Boolean = false)

val LocalLocationFacts = compositionLocalOf { LocationFacts() }

private fun sentences(vararg parts: String?): String = parts.filterNotNull().joinToString(" ")

/** Solo dove gli avvisi passano a un altro posto: chi non ha localita' salvate ha gia' letto che si fermano tutti. */
@Composable
private fun barometerStops(): String? =
  LocalLocationFacts.current.let { if (it.savedPlace && it.barometer) stringResource(R.string.location_barometer_stops) else null }

/** Che cosa cambia con «Consenti sempre», che cosa succede senza e quanto costa. */
@Composable
fun alwaysLocationOffer(): String = sentences(
  stringResource(R.string.location_always_offer, alwaysLocationLabel()),
  stringResource(
    if (LocalLocationFacts.current.savedPlace) R.string.location_always_without else R.string.location_always_without_no_place,
  ),
  barometerStops(),
  stringResource(R.string.location_always_cost),
  stringResource(R.string.location_always_optional),
)

/** Che cosa manca alla posizione, a parole, e il tasto che lo rimedia. */
class LocationRemedy(val title: String, val text: String, val action: String, val fix: () -> Unit)

/** Null se la posizione arriva anche ad app chiusa. */
@Composable
fun LocationAccessState.remedy(): LocationRemedy? = when {
  !access.granted -> LocationRemedy(
    stringResource(R.string.location_off),
    sentences(
      stringResource(if (LocalLocationFacts.current.savedPlace) R.string.location_off_desc else R.string.location_off_desc_no_place),
      barometerStops(),
    ),
    stringResource(if (canAsk) R.string.common_grant else R.string.location_open_settings),
    ::request,
  )
  !access.always -> LocationRemedy(
    stringResource(R.string.location_always_off),
    sentences(
      stringResource(
        if (LocalLocationFacts.current.savedPlace) R.string.location_always_off_desc else R.string.location_always_off_desc_no_place,
      ),
      barometerStops(),
      stringResource(R.string.location_always_follow, alwaysLocationLabel()),
      stringResource(R.string.location_always_cost),
    ),
    stringResource(R.string.common_grant),
    ::requestAlways,
  )
  else -> null
}

/**
 * La proposta di «Consenti sempre» a chi ha gia' l'app: una volta sola. Vera finche' non si risponde; chi la vede nel
 * primo avvio ha gia' risposto li'.
 */
@Composable
fun rememberAlwaysLocationProposal(state: LocationAccessState): AlwaysLocationProposal {
  val memory = LocalFluidFirstUseMemory.current
  val scope = rememberCoroutineScope()
  var open by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(memory) { open = runCatching { memory.read(PROPOSED_KEY) }.getOrDefault("1") == null }
  return AlwaysLocationProposal(open && state.access.granted && !state.access.always) {
    open = false
    scope.launch { runCatching { memory.write(PROPOSED_KEY, "1") } }
  }
}

class AlwaysLocationProposal(val visible: Boolean, val answered: () -> Unit)

private const val PROPOSED_KEY = "location.always.proposed"
private const val CLOSED_KEY = "permission.location.closed"

private tailrec fun Context.findActivity(): Activity? = when (this) {
  is Activity -> this
  is ContextWrapper -> baseContext.findActivity()
  else -> null
}
