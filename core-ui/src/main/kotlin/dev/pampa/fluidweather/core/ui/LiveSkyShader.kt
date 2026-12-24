package dev.pampa.fluidweather.core.ui

import dev.antigravity.fluidengine.ui.glass.backdrop.RuntimeShader
import org.intellij.lang.annotations.Language

/**
 * Ondata 2c-2 · «Cielo vivo»: la sorgente AGSL delle nuvole e della precipitazione della Home, e chi le scrive le uniform.
 *
 * **Solo il disegno.** Ogni numero arriva da Kotlin ([LiveSkyUniforms], calcolate e provate fuori di qui): quanta
 * copertura, da dove viene la luce e di che colore, quanto piove, quanto pende la pioggia col vento. Lo shader non
 * conosce il meteo, conosce i pixel.
 *
 * **Cosa disegna, e cosa no.** Sta *sopra* il gradiente, le stelle e l'astro, che restano i pennelli del Canvas
 * ([SkyGradientPainter], [StarField], [CelestialPainter]) in uno strato che non si ridisegna a ogni fotogramma: qui ci
 * sono le nuvole (fbm illuminato dalla posizione vera della luce, la faccia al sole e la pancia in ombra, il bordo
 * d'argento in controluce), la foschia e la pioggia o la neve su piu' piani in parallasse. L'uscita e' premoltiplicata
 * e trasparente dove il cielo e' sgombro, cosi' sotto si vede il gradiente.
 *
 * **Regole dell'AGSL di Android 13.** Cicli con limiti costanti (le ottave e i piani oltre il budget escono con
 * `break`), nessuna `smoothstep` coi bordi rovesciati (indefinita: si scrive `1 - smoothstep`), nessun array,
 * coordinate in `float` perche' `half` non basta per le posizioni in pixel, e **solo ASCII** nella sorgente
 * (`LiveSkyShaderContractTest` lo controlla, insieme alle uniform e al periodo).
 *
 * **Il tempo gira.** `uTime` ricomincia ogni [LiveSkyClock.PERIOD_SECONDS] (qui `PERIOD`): un `float` che cresce per
 * ore perde precisione e la pioggia comincerebbe a tremare. Perche' al giro non salti niente, ogni moto periodico fa un
 * numero intero di giri nel periodo: le celle della pioggia scendono di un numero intero di righe (e il loro caso si
 * ripete con quelle righe), le oscillazioni hanno frequenze arrotondate a giri interi. La deriva delle nuvole invece
 * non dipende dal tempo ma dalla strada fatta (`uCloudShift`, integrata in Kotlin da [LiveSkyClock]), cosi' un vento
 * nuovo cambia la velocita' senza far saltare il cielo; il rumore si legge in `q - shift`, quindi uno shift che cresce
 * porta le nuvole a destra, come la pioggia e i cumuli del Canvas.
 *
 * **Il testo bianco scritto sul cielo.** Dietro le scritte ([TEXT]) le nuvole prendono il colore di una nuvola in ombra
 * ([TEXT_SHADE]) e la foschia il suo ([TEXT_HAZE]), coi numeri di [TextOnSky]; appena fuori tornano luminose, e il confine
 * segue le nuvole, non il testo. `LiveSkyContrastTest` rifa' il composito per provare che bastano. Dove nessuno dichiara il suo
 * testo resta la regola di prima: in testa nessun canale di una nuvola supera la sua faccia al sole smorzata dal velo
 * ([LiveSkyTint.headerVeil]), cosi' la luminanza non puo' superare quella delle nuvole del Canvas.
 *
 * **Quanto costa.** Il conto grosso sono i campioni di rumore. Per dare luce a una nuvola non se ne prendono altri verso l'astro:
 * ogni ottava della forma da' anche la sua pendenza (`slope`), con gli stessi quattro angoli. Le ottave dopo la prima si calcolano
 * solo dove possono cambiare qualcosa.
 */
internal object LiveSkyShader {

  // I nomi delle uniform: costanti, cosi' scriverle a ogni fotogramma non costruisce stringhe.
  const val SIZE = "uSize"
  const val TIME = "uTime"
  const val UNIT = "uUnit"
  const val DETAIL = "uDetail"
  const val LAYERS = "uLayers"
  const val SEED = "uSeed"
  const val COVER = "uCover"
  const val DEPTH = "uDepth"
  const val CLOUD_SHIFT = "uCloudShift"
  const val CLOUD_LIT = "uCloudLit"
  const val CLOUD_SHADOW = "uCloudShadow"
  const val HAZE = "uHaze"
  const val HAZE_AMOUNT = "uHazeAmount"
  const val HEADER_VEIL = "uHeaderVeil"
  const val TEXT = "uText"
  const val TEXT_SHADE = "uTextShade"
  const val TEXT_HAZE = "uTextHaze"
  const val TEXT_DROP = "uTextDrop"
  const val BODY = "uBody"
  const val LIGHT = "uLight"
  const val BACKLIGHT = "uBacklight"
  const val LIGHT_POWER = "uLightPower"
  const val LIGHT_TINT = "uLightTint"
  const val PRECIP = "uPrecip"
  const val SNOW = "uSnow"
  const val RAIN_SLANT = "uRainSlant"
  const val SNOW_SLANT = "uSnowSlant"
  const val GUST = "uGust"
  const val DROP = "uDrop"

  /**
   * Scrive tutte le uniform di un fotogramma, interpolando da [from] a [to] al punto [t] del passaggio. Solo numeri e
   * nomi costanti: nessun oggetto per fotogramma. I colori vanno come tre float, perche' `setColorUniform` di Android
   * costruirebbe un `Color` e un array a ogni chiamata.
   *
   * @param sceneSeconds il tempo di scena (si riporta al periodo qui); @param cloudShift la strada delle nuvole, da
   *   [LiveSkyClock.cloudShift]; @param seed il seme del giorno, gia' piccolo; [width] e [height] la tela in px;
   *   @param text dove sta il testo bianco scritto sul cielo, null se non ce n'e'; @param follow il posto dell'astro accanto a
   *   quel testo, che cambia senza saltare.
   */
  fun write(
    shader: RuntimeShader,
    from: LiveSkyUniforms,
    to: LiveSkyUniforms,
    t: Float,
    sceneSeconds: Float,
    cloudShift: Float,
    seed: Float,
    width: Float,
    height: Float,
    text: SkyText? = null,
    follow: SkyFollow? = null,
  ) {
    val a = from
    val b = to
    val k = if (t.isFinite()) t.coerceIn(0f, 1f) else 1f
    shader.setFloatUniform(SIZE, width, height)
    shader.setFloatUniform(TIME, LiveSkyClock.shaderSeconds(sceneSeconds))
    shader.setFloatUniform(UNIT, skyUnit(width, height))
    shader.setFloatUniform(DETAIL, b.detail)
    shader.setFloatUniform(LAYERS, b.layers)
    shader.setFloatUniform(SEED, seed)
    shader.setFloatUniform(COVER, mix(a.cover, b.cover, k))
    shader.setFloatUniform(DEPTH, mix(a.cloudDepth, b.cloudDepth, k))
    shader.setFloatUniform(CLOUD_SHIFT, cloudShift)
    shader.setColor(CLOUD_LIT, a.cloudLit.red, b.cloudLit.red, a.cloudLit.green, b.cloudLit.green, a.cloudLit.blue, b.cloudLit.blue, k)
    shader.setColor(CLOUD_SHADOW, a.cloudShadow.red, b.cloudShadow.red, a.cloudShadow.green, b.cloudShadow.green, a.cloudShadow.blue, b.cloudShadow.blue, k)
    shader.setColor(HAZE, a.haze.red, b.haze.red, a.haze.green, b.haze.green, a.haze.blue, b.haze.blue, k)
    shader.setFloatUniform(HAZE_AMOUNT, mix(a.hazeAmount, b.hazeAmount, k))
    shader.setFloatUniform(HEADER_VEIL, mix(a.headerVeil, b.headerVeil, k))
    shader.setFloatUniform(
      TEXT_SHADE,
      LiveSkyUniforms.shadeBetween(a.cloudLit.red, a.textShade.red, b.cloudLit.red, b.textShade.red, k),
      LiveSkyUniforms.shadeBetween(a.cloudLit.green, a.textShade.green, b.cloudLit.green, b.textShade.green, k),
      LiveSkyUniforms.shadeBetween(a.cloudLit.blue, a.textShade.blue, b.cloudLit.blue, b.textShade.blue, k),
    )
    shader.setColor(TEXT_HAZE, a.textHaze.red, b.textHaze.red, a.textHaze.green, b.textHaze.green, a.textHaze.blue, b.textHaze.blue, k)
    shader.setColor(TEXT_DROP, a.textDrop.red, b.textDrop.red, a.textDrop.green, b.textDrop.green, a.textDrop.blue, b.textDrop.blue, k)
    val relief = mix(a.textRelief, b.textRelief, k)
    if (text == null) shader.setFloatUniform(TEXT, 0f, 0f, 0f, relief)
    else shader.setFloatUniform(TEXT, text.shadeLeftPx / height, text.shadeRightPx / height, text.end(height), relief)
    // La luce sta dove il Canvas disegna l'astro, anche in orizzontale e accanto al testo.
    fun place(x: Float, y: Float) = follow?.place(x, y, width, height) ?: TextOnSky.place(x, y, text, width, height)
    val light = place(mix(a.lightX, b.lightX, k), mix(a.lightY, b.lightY, k))
    val body = place(mix(a.bodyX, b.bodyX, k), mix(a.bodyY, b.bodyY, k))
    shader.setFloatUniform(BODY, body.x, body.y, mix(a.gap, b.gap, k))
    shader.setFloatUniform(LIGHT, light.x, light.y)
    shader.setFloatUniform(BACKLIGHT, mix(a.backlight, b.backlight, k))
    shader.setFloatUniform(LIGHT_POWER, mix(a.lightPower, b.lightPower, k))
    shader.setColor(LIGHT_TINT, a.lightTint.red, b.lightTint.red, a.lightTint.green, b.lightTint.green, a.lightTint.blue, b.lightTint.blue, k)
    shader.setFloatUniform(PRECIP, mix(a.precipitation, b.precipitation, k))
    shader.setFloatUniform(SNOW, mix(a.snow, b.snow, k))
    shader.setFloatUniform(RAIN_SLANT, mix(a.rainSlant, b.rainSlant, k))
    shader.setFloatUniform(SNOW_SLANT, mix(a.snowSlant, b.snowSlant, k))
    shader.setFloatUniform(GUST, mix(a.gust, b.gust, k))
    shader.setColor(DROP, a.drop.red, b.drop.red, a.drop.green, b.drop.green, a.drop.blue, b.drop.blue, k)
  }

  private fun mix(a: Float, b: Float, t: Float): Float = a + (b - a) * t

  // Componenti sciolte e non `Color`: leggere `Color.red` non alloca, ma passare due `Color` a un lambda o a un
  // parametro generico potrebbe incapsularli.
  private fun RuntimeShader.setColor(name: String, r0: Float, r1: Float, g0: Float, g1: Float, b0: Float, b1: Float, t: Float) {
    setFloatUniform(name, mix(r0, r1, t), mix(g0, g1, t), mix(b0, b1, t))
  }

  @Language("AGSL")
  const val SOURCE: String = """
// FluidWeather - Ondata 2c-2 - Cielo vivo. Nuvole, foschia e precipitazione sopra il gradiente del Canvas.
// Le coordinate "q" sono in altezze di tela: y = 0 in cima, 1 in fondo; x da 0 a larghezza/altezza.
// Solo ASCII: gli accenti si scrivono con l'apostrofo (cio', piu').

uniform float2 uSize;        // la tela, in px
uniform float  uTime;        // il tempo della scena dentro il periodo, in secondi (fermo col movimento ridotto)
uniform float  uUnit;        // px per unita' di disegno: 360 unita' sul lato corto, come i pennelli del Canvas
uniform float  uDetail;      // ottave delle nuvole: 3 (ridotta) o 5 (piena)
uniform float  uLayers;      // piani di pioggia o neve: 2 o 3
uniform float  uSeed;        // la variazione del giorno

uniform float  uCover;       // copertura 0..1 (0 = niente nuvole)
uniform float  uDepth;       // spessore ottico 0..1: quanto si scuriscono i cuori
uniform float  uCloudShift;  // la strada fatta dalle nuvole, in larghezze di tela (+ verso destra)
uniform float3 uCloudLit;    // la faccia al sole
uniform float3 uCloudShadow; // la pancia in ombra
uniform float3 uHaze;        // la foschia
uniform float  uHazeAmount;  // 0..1
uniform float  uHeaderVeil;  // 0..1: quanto si smorzano le nuvole chiare sotto il testo in testa

uniform float4 uText;        // il testo bianco: sinistra, destra e fondo in altezze di tela (fondo 0 = non ce n'e'); w: quanto
                             // chiaroscuro resta alle nuvole che ha dietro
uniform float3 uTextShade;   // per cosa si moltiplicano li' le nuvole
uniform float3 uTextHaze;    // la foschia li'
uniform float3 uTextDrop;    // e le gocce

uniform float3 uBody;        // dove si disegna l'astro, in px, e quanto le nuvole gli fanno posto (0..1)
uniform float2 uLight;       // dov'e' la luce, in px (anche fuori dalla tela: il sole sotto l'orizzonte)
uniform float  uBacklight;   // +1 la luce sta oltre le nuvole (controluce), -1 alle spalle di chi guarda
uniform float  uLightPower;  // 0 notte senza luna ... 1 pieno giorno
uniform float3 uLightTint;   // il colore della luce

uniform float  uPrecip;      // intensita' 0..1
uniform float  uSnow;        // 0 pioggia ... 1 neve (0,5 nevischio)
uniform float  uRainSlant;   // spostamento orizzontale per unita' di caduta (+ verso destra)
uniform float  uSnowSlant;
uniform float  uGust;        // 0..1: quanto le raffiche fanno respirare la pendenza
uniform float3 uDrop;        // la tinta delle gocce

const float PERIOD = 120.0;  // uguale a LiveSkyClock.PERIOD_SECONDS
const float TAU = 6.2831853;

// Un numero a caso, stabile, per una cella della griglia.
float hash(float2 p) {
  float3 p3 = fract(float3(p.xyx) * 0.1031);
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.x + p3.y) * p3.z);
}

// Rumore a valori, liscio: quattro angoli e un'interpolazione morbida.
float noise(float2 p) {
  float2 i = floor(p);
  float2 f = fract(p);
  float2 u = f * f * (3.0 - 2.0 * f);
  float a = hash(i);
  float b = hash(i + float2(1.0, 0.0));
  float c = hash(i + float2(0.0, 1.0));
  float d = hash(i + float2(1.0, 1.0));
  return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

// Una frequenza (rad/s) arrotondata a un numero intero di giri nel periodo: al giro del tempo non salta.
float loopFreq(float w) {
  return floor(w * PERIOD / TAU + 0.5) * TAU / PERIOD;
}

// Celle al secondo arrotondate a un numero intero di celle nel periodo (almeno una).
float loopRate(float cellsPerSecond) {
  return max(floor(cellsPerSecond * PERIOD + 0.5), 1.0) / PERIOD;
}

// Lo stesso rumore con la sua pendenza (yz), dagli stessi quattro angoli: chi da' luce alle nuvole non ne campiona altro.
float3 slope(float2 p) {
  float2 i = floor(p);
  float2 f = fract(p);
  float2 u = f * f * (3.0 - 2.0 * f);
  float a = hash(i);
  float b = hash(i + float2(1.0, 0.0)) - a;
  float c = hash(i + float2(0.0, 1.0)) - a;
  float d = hash(i + float2(1.0, 1.0)) - a - b - c;
  return float3(a + b * u.x + c * u.y + d * u.x * u.y, 6.0 * f * (1.0 - f) * float2(b + d * u.y, c + d * u.x));
}

// Le ottave fini: solo il bordo che sfilaccia. Con il budget ridotto se ne calcola una.
float detail(float2 p) {
  float d = noise(p * 8.1 + float2(41.3, 17.9)) * 0.667;
  if (uDetail > 4.5) {
    d += noise(p * 16.3 + float2(3.9, 29.1)) * 0.333;
  } else {
    d += 0.1665;
  }
  return d;
}

// Dalla tela al rumore, in prospettiva: piu' giu' (piu' lontano, verso l'orizzonte) le nuvole sono piu' piccole e piu'
// schiacciate. Piu' larghe che alte, come i cumuli.
float2 cloudSpace(float2 q) {
  return float2(q.x * (4.2 + 3.0 * q.y), q.y * (7.0 + 5.0 * q.y));
}

// Una goccia: un tratto verticale nella griglia "raddrizzata" dalla pendenza. Testa piena, coda che sfuma.
float rainLayer(float2 fc, float near, float slant, float layer) {
  float2 cell = float2(mix(9.0, 22.0, near), mix(60.0, 130.0, near)) * uUnit;
  float rate = loopRate(mix(0.55, 1.0, near) * uSize.y / cell.y);
  float2 p = float2(fc.x - slant * fc.y, fc.y - uTime * rate * cell.y) + float2(layer * 57.0, layer * 113.0) * uUnit;
  float2 id = floor(p / cell);
  id.y = mod(id.y, rate * PERIOD);
  float2 local = fract(p / cell);
  float h = hash(id + layer * 19.7);
  float chance = uPrecip * mix(0.45, 1.1, near) * (1.0 - uSnow);
  if (h > chance) {
    return 0.0;
  }
  float len = mix(0.30, 0.42, near);
  float dx = 0.2 + 0.6 * hash(id + 7.1 + layer);
  float dy = len + (1.0 - len) * hash(id + 3.7 + layer);
  float width = mix(0.9, 1.9, near) * uUnit;
  float across = abs(local.x - dx) * cell.x;
  float along = (local.y - dy) * cell.y;
  float core = 1.0 - smoothstep(width * 0.35, width, across);
  float tail = smoothstep(-len * cell.y, 0.0, along) * (1.0 - smoothstep(0.0, width, along));
  return core * tail * mix(0.2, 0.46, near);
}

// Un fiocco: un disco che ondeggia nella sua cella; i vicini sono grandi e sfocati.
float snowLayer(float2 fc, float near, float slant, float layer) {
  float size = mix(26.0, 60.0, near) * uUnit;
  float rate = loopRate(mix(0.055, 0.14, near) * uSize.y / size);
  float2 p = float2(fc.x - slant * (0.5 + 0.5 * near) * fc.y, fc.y - uTime * rate * size) + float2(layer * 71.0, layer * 37.0) * uUnit;
  float2 id = floor(p / size);
  id.y = mod(id.y, rate * PERIOD);
  float2 local = fract(p / size);
  float h = hash(id + layer * 23.3);
  float chance = uPrecip * mix(0.5, 0.9, near) * uSnow;
  if (h > chance) {
    return 0.0;
  }
  float sway = sin(uTime * loopFreq(0.6 + h) + h * TAU) * 0.18;
  float2 center = float2(0.3 + 0.4 * hash(id + 5.3) + sway, 0.3 + 0.4 * hash(id + 9.1));
  float radius = mix(1.0, 3.6, near) * uUnit * (0.55 + 0.9 * hash(id + 2.9));
  float dist = length((local - center) * size);
  float soft = mix(0.85, 0.45, near);
  return (1.0 - smoothstep(radius * soft, radius, dist)) * mix(0.35, 0.9, near);
}

half4 main(float2 fc) {
  float2 q = fc / uSize.y;
  float aspect = uSize.x / uSize.y;
  // Il rumore si legge in q + drift: con drift = -shift un dettaglio del rumore va verso destra quando lo shift cresce.
  float2 drift = float2(-uCloudShift * aspect, 0.0);
  float4 color = float4(0.0);
  // Quanto il cielo e' chiuso: da qui in su le nuvole sono una coltre continua, morbida, che scende fino all'orizzonte.
  float closed = smoothstep(0.62, 0.86, uCover);
  // Quanto questo punto e' fuori dal testo bianco (0 dietro le scritte), di lato e in basso: gli stessi tratti di TextOnSky.behind.
  float release = mix(0.34, 0.2, smoothstep(0.0, 0.1, uCover) * (1.0 - closed));
  float2 off = uText.z > 0.0 ? max(float2(max(uText.x - q.x, q.x - uText.y) / 0.22, (q.y - uText.z) / release), 0.0) : float2(9.0);
  float text = 1.0 - smoothstep(0.0, 1.0, length(off));

  // 1) Le nuvole: fitte in alto, sempre piu' rade e sfumate verso l'orizzonte, dove si sciolgono nel cielo.
  if (uCover > 0.001 && q.y < 0.86 + closed) {
    float2 seed = float2(uSeed, uSeed * 0.37);
    float2 p = cloudSpace(q + drift) + seed;
    // Da forma a densita'. La soglia e' tarata sulla distribuzione del rumore: con copertura c resta nuvola circa la frazione c
    // della fascia. Lontano la soglia sale e il bordo si allarga: nuvole piu' rade e senza contorno, come attraverso l'aria.
    float far = smoothstep(0.28, 0.85, q.y);
    float threshold = 0.66 - 0.42 * uCover + far * (0.30 - 0.16 * uCover);
    float edge = mix(0.1, 0.34, max(far, 0.75 * closed));
    float3 big = slope(p) * 0.5714;
    float body = big.x;
    float2 hill = big.yz;
    float d = 0.0;
    // Le ottave dopo la prima aggiungono al piu' 0,54: se non bastano ad arrivare alla soglia, qui e' sereno.
    if (closed > 0.0 || body + 0.54 > threshold) {
      float3 middle = slope(p * 2.03 + float2(13.7, 7.3));
      float3 small = slope(p * 4.07 + float2(27.1, 3.9));
      body += middle.x * 0.2857 + small.x * 0.1429;
      hill += middle.yz * 0.46 + small.yz * 0.26;
      float n = body;
      // Le ottave fini sfilacciano il bordo: si calcolano solo li', e in una coltre morbida non servono.
      if (closed < 0.5 && abs(body - threshold - edge * 0.5) < edge * 0.5 + 0.11) {
        n += (detail(p) - 0.5) * 0.22;
      }
      d = max(smoothstep(threshold, threshold + edge, n), min(closed * (0.62 + 0.6 * body), 1.0));
      // La fine e' lunga e la decide la nuvola: le piu' spesse arrivano piu' in basso, e non c'e' una riga dove finiscono tutte.
      d *= 1.0 - smoothstep(0.34, 0.86 + 0.34 * closed, q.y + (0.5 - body) * 0.5 * (1.0 - far * (1.0 - closed)));
      // Con poche nuvole l'astro si vede sempre: verso di lui si assottigliano, e di piu' dove sono gia' sottili, cosi' il chiarore
      // non e' un cerchio. Le distanze sono in raggi del disco (0,046 del lato corto, 16,5 unita').
      d *= 1.0 - uBody.z * (1.0 - smoothstep(1.0, 7.0, length(fc - uBody.xy) / (16.5 * uUnit) + (body - 0.45) * 7.0));
      // Verso il sereno la soglia da sola lascia ancora nuvole: le ultime sfumano, invece di sparire in un fotogramma.
      d *= smoothstep(0.0, 0.08, uCover);
    }
    if (d > 0.002) {
      // La luce: la pendenza della forma verso l'astro. Dove da quella parte c'e' meno nuvola, la faccia e' illuminata.
      float2 toLight = uLight / uSize.y - q;
      // Addosso all'astro la direzione si accorcia fino a zero: se no si ribalta di colpo e li' nasce una punta d'ombra.
      // Sotto una coltre la luce viene da una parte sola, diffusa: se girasse intorno all'astro le nuvole farebbero un vortice.
      float2 dir = mix(toLight / max(length(toLight), 0.08), float2(0.7, -0.5), closed * 0.75);
      // Lo stesso passo, dalla tela al rumore (la derivata di cloudSpace).
      float2 climb = float2((4.2 + 3.0 * q.y) * dir.x + 3.0 * (q.x + drift.x) * dir.y, (7.0 + 10.0 * q.y) * dir.y);
      float lit = clamp(0.55 - dot(hill, climb) * 0.13, 0.0, 1.0);
      // Una nuvola sottile diffonde la luce invece di fare ombra: il bordo non diventa una macchia scura.
      lit = mix(0.8, lit, smoothstep(0.0, 0.6, d));
      // Luce alle spalle: le facce sono illuminate in pieno. Controluce: i cuori si scuriscono.
      lit = mix(lit, 1.0, max(-uBacklight, 0.0) * 0.35);
      float core = smoothstep(0.35, 1.0, d) * uDepth;
      float3 cloud = mix(uCloudShadow, uCloudLit, lit * (1.0 - core * 0.55));
      // Vicino all'astro le nuvole si scaldano, e in controluce il bordo sottile brucia d'argento.
      float near = exp(-dot(toLight, toLight) * 7.0);
      float rim = d * (1.0 - d) * 4.0;
      float silver = rim * max(uBacklight, 0.0) * near;
      cloud += uLightTint * uLightPower * (near * 0.35 * lit + silver * 0.6);
      cloud = clamp(cloud, 0.0, 1.0);
      // Sotto la testata (il testo bianco) nessun canale supera la faccia al sole smorzata dal velo: la luminanza non
      // puo' superare quella delle nuvole del Canvas. Sotto il testo il limite sfuma e la luce torna libera.
      float header = 1.0 - smoothstep(0.18, 0.40, q.y);
      float3 cap = uCloudLit * (1.0 - uHeaderVeil * header * (uText.z > 0.0 ? 0.0 : 1.0));
      float band = max(1.0 - smoothstep(0.36, 0.48, q.y), text);
      cloud = mix(cloud, min(cloud, cap), band);
      // Dietro il testo una nuvola in ombra, dello stesso colore ovunque e con meno chiaroscuro. Fuori torna chiara prima dove ha
      // piu' corpo e di lato dove prende il sole: il confine e' fatto di nuvole.
      float2 outside = float2(off.x * clamp(lit * 3.0 - 1.2, 0.0, 1.2), off.y * (0.3 + 1.6 * body));
      cloud = mix(cloud, mix(uCloudLit, cloud, uText.w) * uTextShade, 1.0 - smoothstep(0.0, 1.0, length(outside)));
      float alpha = d * 0.95;
      color = float4(cloud * alpha, alpha);
    }
  }

  // 2) La foschia: un velo che cresce verso l'orizzonte, a bande che vanno col vento (nebbia, pioggia forte).
  if (uHazeAmount > 0.001) {
    float bands = 0.75 + 0.5 * noise(float2((q.x + drift.x) * 1.3, q.y * 6.0 + uSeed));
    float haze = clamp(uHazeAmount * (0.35 + 0.65 * smoothstep(0.15, 1.0, q.y)) * bands, 0.0, 1.0);
    color = color * (1.0 - haze) + float4(mix(uHaze, uTextHaze, text) * haze, haze);
  }

  // 3) La pioggia e la neve: piani in parallasse, il lontano per primo. Le raffiche fanno respirare la pendenza.
  if (uPrecip > 0.001) {
    float breath = 1.0 + uGust * 0.5 * (0.6 * sin(uTime * loopFreq(0.7)) + 0.4 * sin(uTime * loopFreq(1.9) + 1.3));
    for (int i = 0; i < 3; i++) {
      float layer = float(i);
      if (layer >= uLayers) {
        break;
      }
      float near = layer / max(uLayers - 1.0, 1.0);
      float drop = 0.0;
      if (uSnow < 0.999) {
        drop = rainLayer(fc, near, uRainSlant * breath, layer);
      }
      float flake = 0.0;
      if (uSnow > 0.001) {
        flake = snowLayer(fc, near, uSnowSlant * breath, layer);
      }
      color = color * (1.0 - drop) + float4(mix(uDrop, uTextDrop, text) * drop, drop);
      color = color * (1.0 - flake) + float4(flake, flake, flake, flake);
    }
  }

  return half4(color);
}
"""
}
