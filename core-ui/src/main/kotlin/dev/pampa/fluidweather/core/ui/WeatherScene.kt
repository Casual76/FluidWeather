package dev.pampa.fluidweather.core.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.imageResource
import android.util.Log
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.AnimationUtils
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.produceState
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassAmbient
import dev.antigravity.fluidengine.ui.glass.backdrop.RuntimeShader
import dev.antigravity.fluidengine.ui.glass.backdrop.asComposeShader
import dev.antigravity.fluidengine.ui.glass.backdrop.rememberFluidRuntimeShader
import dev.pampa.fluidweather.core.model.SolarEphemeris
import kotlin.math.roundToInt
import java.time.ZoneId
import java.util.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/**
 * Il cielo animato a tutto schermo: gradiente atmosferico per fase del giorno, il sole o la luna
 * (con la sua fase vera) al loro posto, cumuli con la faccia al sole e la pancia in ombra o la
 * coltre del cielo coperto, cirri, stelle che tremolano e la Via Lattea nelle notti pulite,
 * pioggia e neve su piu' piani, i lampi del temporale, la nebbia a bande.
 *
 * **Ogni fotogramma di questa scena non costa solo questa scena.** Il cielo e' la sorgente del
 * vetro: quando si ridisegna, il suo sottoalbero viene registrato di nuovo in un GraphicsLayer e
 * ogni pannello che lo campiona (nove tessere, la barra, la pillola, i pannelli aperti) rifa' la
 * propria catena di effetti. Misurato sul telefono il 2026-09-03, a schermo fermo: 213 fotogrammi
 * in 5 secondi, **tutti** oltre il budget, 69 ms l'uno sul thread della UI. Da qui le tre regole:
 *
 * 1. [running] falso quando la scena non si vede (un foglio aperto sopra, l'app in background):
 *    non e' una decorazione da tenere viva sotto qualcos'altro.
 * 2. Il tempo avanza al massimo [SceneFrameMillis]: le nuvole si spostano di un centesimo di
 *    schermo al secondo, e a 30 Hz invece che a 120 nessuno vede la differenza. Tre fotogrammi su
 *    quattro non toccano piu' nessuno stato, quindi non invalidano niente.
 * 3. Fuori dal ciclo di vita non si anima: `repeatOnLifecycle(RESUMED)`.
 *
 * I pennelli vivono in [SkyPainters.kt] e non qui dentro: il widget di sistema rasterizza **gli
 * stessi** in una bitmap, ed e' l'unico modo perche' i due cieli non possano divergere.
 *
 * **Ondata 2c-2 · «Cielo vivo».** Con [liveSky] (la Home) e uno shader AGSL disponibile
 * ([rememberFluidRuntimeShader]: da Android 13, se il compilatore del dispositivo lo accetta) il cielo e' due strati:
 * sotto il gradiente, le stelle e l'astro, coi pennelli di sempre, registrati solo quando cambiano i colori; sopra
 * [LiveSkyShader], un solo `RuntimeShader` con le nuvole fbm illuminate dalla luce vera, la foschia e la pioggia o la
 * neve inclinate dal vento. Le uniform si calcolano in [LiveSkyUniforms] (pure, provate), il passo in [LiveSkyMotion]
 * (il [SceneBudget], fermo col movimento ridotto o se non c'e' niente che si muove). Senza shader resta il Canvas, lo
 * stesso codice di prima; e se il cielo vivo lancia mentre disegna (un'uniform che il compilatore del dispositivo ha
 * tolto, un driver), da quel fotogramma e per tutto il processo resta il Canvas ([LiveSkyHealth]), senza crash.
 *
 * Nel cielo vivo le stelle sono **ferme**: stanno nello strato che non legge il tempo, e farle tremolare vorrebbe dire
 * ridisegnare anche quello a ogni fotogramma. Di notte, col sereno, il cielo vivo non ha niente da muovere e il ciclo
 * non parte: e' la scelta che costa meno batteria.
 */
@Composable
fun WeatherScene(
  state: SkyState,
  quality: SceneQuality,
  modifier: Modifier = Modifier,
  /** Falso mentre la scena e' coperta o l'app non e' davanti: il tempo si ferma dov'e'. */
  running: Boolean = true,
  /** Passo minimo fra fotogrammi in ms (dal [SceneBudget] reattivo: 33 / 50 / 67 ms, 0 = fermo). */
  frameIntervalMillis: Long = SceneFrameMillis,
  /** Ondata 2c-2 · Il cielo vivo in AGSL (la Home). Falso: sempre il Canvas, come prima (l'onboarding). */
  liveSky: Boolean = false,
  /** Ondata 2c-2 · Il vento di adesso ([LiveSkyTimeline.windNow]): pendenza di pioggia e neve, deriva delle nuvole. */
  wind: LiveSkyWind = LiveSkyWind.Calm,
  /**
   * Ondata 2c-2 · «Il cielo nel tempo»: l'ora che il dito guarda sul grafico orario ([LiveSkyTimeline.at]); null =
   * adesso. Col cielo vivo cambia tutto (sole, nuvole, pioggia, vento); col Canvas si ritinge e l'astro si sposta, ma
   * le nuvole restano quelle di adesso, per non ricostruire la scena a ogni ora sotto il dito.
   */
  preview: LiveSkyMoment? = null,
  /**
   * Ondata 2c-2 · Il fuso in cui leggere il giorno dell'astro (quale alba, quale tramonto): quello della localita', come
   * le pagine Sole e Luna.
   */
  zone: ZoneId,
  /** Per chi riceve giorno e notte senza coordinate e aggiorna già l'astro insieme al dato. */
  bodyOverride: CelestialBody? = null,
  /** Il testo bianco scritto direttamente su questo cielo, che sotto di lui si fa piu' profondo ([TextOnSky]); null: nessuno. */
  text: SkyText? = null,
) {
  // Lo shader si chiede solo per il cielo vivo: null sotto Android 13 o se il compilatore lo rifiuta.
  val shader = if (liveSky) rememberFluidRuntimeShader(LiveSkyShader.SOURCE) else null
  val path = LiveSkyRenderPath.choose(liveSky, shader != null, LiveSkyHealth.failed)

  // L'astro e l'altezza solare si ricalcolano a ogni minuto di orologio, non a ogni fotogramma.
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val lifecycleState by lifecycle.currentStateAsState()
  val trackSun = running && bodyOverride == null
  val minute by produceState(System.currentTimeMillis() / 60_000L, trackSun, lifecycle) {
    if (!trackSun) return@produceState
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      while (isActive) { value = System.currentTimeMillis() / 60_000L; delay(60_000L) }
    }
  }
  val stateWithSun = remember(state, minute) {
    if (state.sunAltitudeDegrees != null || state.latitude == null || state.longitude == null) {
      state
    } else {
      val now = System.currentTimeMillis()
      val alt = SolarEphemeris.elevationDegrees(now, state.latitude, state.longitude)
      val rising = SolarEphemeris.elevationDegrees(now + 600_000L, state.latitude, state.longitude) > alt
      state.copy(sunAltitudeDegrees = alt, solarMorning = rising)
    }
  }
  // Ondata 2c-2: lo stato di adesso, e quello che si dipinge (l'ora sotto il dito, se c'e'). Senza anteprima sono lo
  // stesso oggetto, e il Canvas fa esattamente quello che faceva.
  val nowRendered = remember(stateWithSun) { stateWithSun.forRendering() }
  val shown = preview?.state
  val rendered = if (shown == null) nowRendered else remember(shown) { shown.forRendering() }
  val decorative = LocalFluidMotionPolicy.current.allowDecorativeMotion
  val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
  val animated = sceneMotionAllowed(quality, decorative, running, resumed) && frameIntervalMillis > 0L
  val sky = remember(rendered) { SkyPalette.sky(rendered) }

  // Il passaggio: il meteo che cambia si dissolve con calma come sempre; lo scrub ritinge subito; il rilascio torna ad
  // adesso morbido. Col movimento ridotto o la scena ferma per il budget, tutto istantaneo.
  val previewing = preview != null
  val lastPreviewing = remember { PreviewMemory() }
  val transition = LiveSkyMotion.transition(previewing, lastPreviewing.value)
  SideEffect { lastPreviewing.value = previewing }
  val transitionAnimated = LiveSkyMotion.transitionAnimated(transition, animated, quality, decorative, resumed)
  val transitionMillis = LiveSkyMotion.transitionMillis(transition, transitionAnimated)

  // Il cielo cambia colore con calma: un fronte che arriva e' una dissolvenza, non uno scatto.
  // Si animano le cinque fermate e i tre colori delle nuvole, e il fotogramma legge quelli.
  val stops = sky.stops.mapIndexed { index, (_, color) ->
    animatedSkyColor(color, "sky-$index", transitionAnimated, transitionMillis)
  }
  val cloud = animatedSkyColor(sky.cloudColor, "cloud", transitionAnimated, transitionMillis)
  val cloudShadow = animatedSkyColor(sky.cloudShadow, "cloud-shadow", transitionAnimated, transitionMillis)
  val haze = animatedSkyColor(sky.hazeColor, "haze", transitionAnimated, transitionMillis)

  val previewAt = preview?.atMillis
  // Albe e tramonti una volta per giorno: lo scrub passa per molte ore dello stesso giorno.
  val days = remember(state.latitude, state.longitude, zone) { CelestialDays() }
  val body = bodyOverride ?: remember(state.latitude, state.longitude, minute, previewAt, zone) {
    Celestial.at(previewAt ?: System.currentTimeMillis(), state.latitude, state.longitude, zone, days)
  }
  // Le uniform del cielo vivo: un oggetto per ogni cambio di cielo, mai uno per fotogramma.
  val target = if (path == SkyRenderPath.SHADER) {
    val shownWind = preview?.wind ?: wind
    remember(rendered, sky, body, shownWind, quality, minute, previewAt) {
      val azimuth = if (rendered.latitude != null && rendered.longitude != null) {
        SolarEphemeris.azimuthDegrees(previewAt ?: System.currentTimeMillis(), rendered.latitude, rendered.longitude)
      } else {
        null
      }
      LiveSkyUniforms.of(sky, rendered, body, azimuth, shownWind, quality)
    }
  } else {
    null
  }
  // Il passaggio fra due cieli vivi, e se in cielo c'e' qualcosa da muovere: anche la pioggia che sfuma verso il
  // sereno, finche' sfuma.
  val animator = if (target != null) remember { LiveSkyAnimator(target) } else null
  if (animator != null && target != null) {
    val millis by rememberUpdatedState(transitionMillis)
    LaunchedEffect(animator, target) { animator.retarget(target, millis) }
  }
  val skyMoving = if (animator != null) {
    remember(animator) {
      derivedStateOf { LiveSkyMotion.needsMotion(animator.to.hasMotion, animator.from.hasMotion, animator.transitioning) }
    }.value
  } else {
    false
  }

  val ambient = rememberFluidGlassAmbient()
  var frameSeconds by remember { mutableFloatStateOf(0f) }
  // Il Canvas gira come prima; il cielo vivo col passo di LiveSkyMotion (fermo se niente si muove).
  val loopInterval = when (path) {
    SkyRenderPath.CANVAS -> if (animated) frameIntervalMillis else 0L
    SkyRenderPath.SHADER -> LiveSkyMotion.frameIntervalMillis(
      quality, frameIntervalMillis, decorative, running, resumed, skyMoving,
    )
  }
  val loopOn = loopInterval > 0L
  val frameNanos = (loopInterval.coerceAtLeast(16L)) * 1_000_000L
  val view = LocalView.current
  LaunchedEffect(loopOn, running, lifecycle, ambient, frameNanos, view) {
    if (!loopOn || !running) return@LaunchedEffect
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      // Il tempo riparte da dove si era fermato: riprendendo l'app le nuvole non saltano.
      val startNanos = withInfiniteAnimationFrameNanos { it } - (frameSeconds * 1_000_000_000f).toLong()
      view.onAmbientFrames(frameNanos) { now ->
        // F7.38b / C8b: segna il fotogramma come animazione d'ambiente cosi' WindowFrames
        // non lo scambia per uno scorrimento degradando l'ottica del vetro a pagina ferma.
        ambient.markFrame(now)
        frameSeconds = (now - startNanos) / 1_000_000_000f
      }
    }
  }

  // La fotografia della luna: `imageResource` la decodifica una volta e la ricorda.
  val moon = if (body?.kind == CelestialBody.Kind.MOON) ImageBitmap.imageResource(R.drawable.moon_nearside) else null
  val seed = remember(minute / (24 * 60), zone) { SkyVariation.seedFor(System.currentTimeMillis(), zone) }

  val follow = rememberSkyFollow(text, animated = decorative && running && quality != SceneQuality.STATIC)

  if (path == SkyRenderPath.SHADER && shader != null && animator != null) {
    LiveSkyLayers(
      shader = shader,
      animator = animator,
      sky = sky,
      stops = stops,
      cloud = cloud,
      cloudShadow = cloudShadow,
      haze = haze,
      body = body,
      moon = moon,
      quality = quality,
      seed = seed,
      seconds = { frameSeconds },
      text = text,
      follow = follow,
      modifier = modifier,
    )
    return
  }

  // ---------------------------------------------------------------------------------------- il Canvas di sempre

  // La geometria della scena (dove stanno le nuvole, le stelle, i fiocchi) si decide una volta e
  // resta finche' non cambia il tempo. La copertura si arrotonda al 10%: un 43% che diventa 44%
  // non deve rifare le nuvole da capo. Ondata 2c-2: e' quella di adesso anche durante lo scrub.
  val coverBucket = ((nowRendered.cloudCoverPercent ?: SkyPalette.defaultCover(nowRendered.kind)) / 10.0).roundToInt() * 10.0
  // Esclude `sunAltitudeDegrees`/`solarMorning` dalla chiave del painter: la geometria di nuvole e
  // stelle non dipende dal grado solare (i colori si' e si interpolano gia' a costo zero sopra).
  val painterState = nowRendered.copy(cloudCoverPercent = coverBucket, sunAltitudeDegrees = null, solarMorning = null)
  val request = PainterRequest(painterState, quality, SkyVariation.seedFor(System.currentTimeMillis(), zone))
  // Integrating a fresh optical texture must not stall Compose/the glass render thread.
  // A stale painter is never reused across a hard rain/uncertainty/context transition.
  val prepared by produceState<Pair<PainterRequest, SkyScenePainter>?>(null, request) {
    value = withContext(Dispatchers.Default) {
      request to SkyScenePainter(request.state, request.quality, request.seed)
    }
  }
  val painter = prepared?.takeIf { it.first == request }?.second

  Canvas(modifier) {
    val animatedSky = animatedSky(sky, stops, cloud, cloudShadow, haze)
    val shown = if (text == null) animatedSky else TextOnSky.deepen(animatedSky, text.end(size.height))
    val light = if (text == null || body == null) body else TextOnSky.clear(body, text, size, shown, follow)
    if (painter != null) painter.draw(this, shown, light, frameSeconds, moon, text)
    else SkyGradientPainter.draw(this, shown)
  }
}

/**
 * Ondata 2c-2 · I due strati del cielo vivo.
 *
 * Sotto, il gradiente, le stelle (ferme: lo strato non legge il tempo) e l'astro, coi pennelli del Canvas; ha un suo
 * `graphicsLayer`, quindi si registra solo quando cambiano i colori o l'astro, non a ogni fotogramma. Sopra, lo shader:
 * un solo `RuntimeShader` e un solo [ShaderBrush], ricordati; a ogni fotogramma si scrivono le uniform (solo numeri,
 * nomi costanti, nessun oggetto nuovo) e si disegna un rettangolo. Anche lui ha un suo `graphicsLayer`: il suo
 * fotogramma non ri-registra lo strato sotto. Le stelle dello strato sotto sono ferme (t = 0): vedi [WeatherScene].
 * Un'eccezione mentre si scrivono le uniform o si disegna passa il processo al Canvas ([LiveSkyHealth]).
 */
@Composable
private fun LiveSkyLayers(
  shader: RuntimeShader,
  animator: LiveSkyAnimator,
  sky: SkyPalette.Sky,
  stops: List<State<Color>>,
  cloud: State<Color>,
  cloudShadow: State<Color>,
  haze: State<Color>,
  body: CelestialBody?,
  moon: ImageBitmap?,
  quality: SceneQuality,
  seed: Int,
  seconds: () -> Float,
  text: SkyText?,
  follow: SkyFollow?,
  modifier: Modifier,
) {
  val stars = remember(quality, seed) { StarField(quality, Random(seed.toLong())) }
  val brush = remember(shader) { ShaderBrush(shader.asComposeShader()) }
  val clock = remember { LiveSkyClock() }
  // Il seme del giorno, piccolo: un float grande toglierebbe precisione al rumore.
  val shaderSeed = (seed % 997) * 0.173f

  Box(modifier) {
    Canvas(Modifier.matchParentSize().graphicsLayer()) {
      val animatedSky = animatedSky(sky, stops, cloud, cloudShadow, haze).let {
        if (text == null) it else TextOnSky.deepen(it, text.end(size.height))
      }
      SkyGradientPainter.draw(this, animatedSky)
      if (animatedSky.starAlpha > 0f) stars.draw(this, 0f, animatedSky)
      // L'ordine e' quello del Canvas: l'astro sta DIETRO le nuvole, che sono nello strato sopra.
      body?.let { CelestialPainter.draw(this, if (text == null) it else TextOnSky.clear(it, text, size, animatedSky, follow), animatedSky, moon) }
    }
    Spacer(
      Modifier
        .matchParentSize()
        .graphicsLayer()
        .drawBehind {
          if (!LiveSkyHealth.failed) {
            try {
              animator.write(shader, seconds(), clock, shaderSeed, text, follow, this)
              drawRect(brush)
            } catch (error: RuntimeException) {
              // IllegalArgumentException per un'uniform che il dispositivo non conosce, o un errore del driver: il cielo
              // non vale un crash. Da qui in poi il Canvas.
              LiveSkyHealth.fail(error)
            }
          }
        },
    )
  }
}

/**
 * Ondata 2c-2 · Il passaggio fra due cieli del cielo vivo: [from] e [to] sono due [LiveSkyUniforms] fatte una volta
 * per cambio, [progress] va da 0 a 1. Il disegno interpola campo per campo mentre scrive le uniform, senza costruire un
 * oggetto per fotogramma; un oggetto nuovo nasce solo quando il cielo cambia a meta' passaggio (il punto di partenza).
 */
@Stable
private class LiveSkyAnimator(initial: LiveSkyUniforms) {
  var from by mutableStateOf(initial)
    private set
  var to by mutableStateOf(initial)
    private set
  private val progress = Animatable(1f)

  /** Vero mentre il passaggio e' in corso: e' uno stato, chi lo legge si aggiorna quando finisce. */
  val transitioning: Boolean get() = progress.isRunning

  suspend fun retarget(target: LiveSkyUniforms, millis: Int) {
    if (target == to && progress.value >= 1f) return
    if (millis <= 0) {
      from = target
      to = target
      progress.snapTo(1f)
      return
    }
    from = LiveSkyUniforms.lerp(from, to, progress.value)
    to = target
    progress.snapTo(0f)
    progress.animateTo(1f, FluidMotion.color(millis))
  }

  /** Scrive tutte le uniform per questo fotogramma ([LiveSkyShader.write]). Solo numeri: nessuna allocazione. */
  fun write(shader: RuntimeShader, sceneSeconds: Float, clock: LiveSkyClock, seed: Float, text: SkyText?, follow: SkyFollow?, scope: DrawScope) {
    val a = from
    val b = to
    val t = progress.value.coerceIn(0f, 1f)
    val drift = a.cloudDrift + (b.cloudDrift - a.cloudDrift) * t
    LiveSkyShader.write(
      shader = shader,
      from = a,
      to = b,
      t = t,
      sceneSeconds = sceneSeconds,
      cloudShift = clock.cloudShift(sceneSeconds, drift),
      seed = seed,
      width = scope.size.width,
      height = scope.size.height,
      text = text,
      follow = follow,
    )
  }
}

/**
 * Ondata 2c-2 · La salute del cielo vivo in questo processo. Alla prima eccezione mentre disegna, il cielo vivo si
 * spegne per sempre (fino al riavvio dell'app) e resta il Canvas: un cielo meno vivo e' meglio di un crash, e riprovare a
 * ogni fotogramma vorrebbe dire una riga di log e un fotogramma perso ogni volta. E' uno stato di Compose, scritto sul
 * filo principale dal disegno: chi sceglie il percorso lo rilegge e ricompone sul Canvas.
 */
internal object LiveSkyHealth {
  private const val LogTag = "LiveSky"
  private val failedState = mutableStateOf(false)

  val failed: Boolean get() = failedState.value

  fun fail(error: Throwable) {
    if (failedState.value) return
    failedState.value = true
    Log.e(LogTag, "Il cielo vivo ha lanciato mentre disegnava: da qui in poi il Canvas", error)
  }
}

/** Ricorda se il fotogramma prima c'era un'anteprima: decide se questo passaggio e' un rilascio. */
private class PreviewMemory {
  var value: Boolean = false
}

/** La tavolozza coi colori animati: la legge il disegno, cosi' la dissolvenza non ricompone niente. */
private fun animatedSky(
  sky: SkyPalette.Sky,
  stops: List<State<Color>>,
  cloud: State<Color>,
  cloudShadow: State<Color>,
  haze: State<Color>,
): SkyPalette.Sky = sky.copy(
  stops = sky.stops.mapIndexed { index, (at, _) -> at to stops[index].value },
  gradient = listOf(stops[0].value, stops[2].value, stops[4].value),
  cloudColor = cloud.value,
  cloudShadow = cloudShadow.value,
  hazeColor = haze.value,
)

private data class PainterRequest(val state: SkyState, val quality: SceneQuality, val seed: Int)

@Composable
private fun animatedSkyColor(target: Color, label: String, animated: Boolean, durationMillis: Int): State<Color> =
  if (animated) animateColorAsState(target, FluidMotion.color(durationMillis), label = label)
  else rememberUpdatedState(target)

/**
 * Il passo del cielo: 30 fotogrammi al secondo. Non e' una resa piu' bassa, e' la stessa scena
 * campionata al ritmo con cui si muove davvero — e su un telefono a 120 Hz sono tre invalidazioni
 * del vetro risparmiate su quattro.
 */
private const val SceneFrameMillis = SceneBudgetPolicy.FPS_30_MILLIS

/**
 * Il ciclo di un'animazione d'ambiente, un passo ogni [stepNanos] al battito comune ([LiveSkyMotion.nextFrame]). [draw] scrive
 * nell'orologio dei fotogrammi di Compose e non dopo un `awaitFrame`, che riprende a disegno gia' passato: cosi' quello che
 * scrive si vede nello stesso fotogramma, insieme a chi altro disegna li'. Finche' gira ascolta che cosa disegna la finestra.
 */
internal suspend fun View.onAmbientFrames(stepNanos: Long, draw: (Long) -> Unit) {
  val listener = ViewTreeObserver.OnDrawListener { LiveSkyMotion.sharedBeat.drawn(AnimationUtils.currentAnimationTimeMillis() * 1_000_000L) }
  val observer = viewTreeObserver.apply { addOnDrawListener(listener) }
  try {
    var last = 0L
    while (true) last = LiveSkyMotion.nextFrame(last, stepNanos, ::delay, { withInfiniteAnimationFrameNanos(it) }, draw = draw)
  } finally {
    (if (observer.isAlive) observer else viewTreeObserver).removeOnDrawListener(listener)
  }
}
