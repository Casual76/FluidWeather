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
 * **Il testo bianco scritto sul cielo.** Fin dove arriva ([TEXT_END]) nuvole, foschia e gocce si moltiplicano per
 * [TEXT_SHADE] ([TextOnSky]), e `LiveSkyContrastTest` rifa' il composito per provare che bastano. Dove nessuno dichiara il
 * suo testo resta la regola di prima: in testa nessun canale di una nuvola supera la sua faccia al sole smorzata dal velo
 * ([LiveSkyTint.headerVeil]), cosi' la luminanza non puo' superare quella delle nuvole del Canvas.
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
  const val TEXT_SHADE = "uTextShade"
  const val TEXT_END = "uTextEnd"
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
   *   @param textEnd fin dove arriva il testo bianco scritto sul cielo ([SkyText]), in altezze di tela: 0 se non ce n'e'.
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
    textEnd: Float = 0f,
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
    shader.setColor(TEXT_SHADE, a.textShade.red, b.textShade.red, a.textShade.green, b.textShade.green, a.textShade.blue, b.textShade.blue, k)
    shader.setFloatUniform(TEXT_END, textEnd)
    // La luce sta dove il Canvas disegna l'astro, anche in orizzontale.
    val lightY = CelestialPainter.screenY(mix(a.lightY, b.lightY, k), width, height)
    shader.setFloatUniform(LIGHT, mix(a.lightX, b.lightX, k) * width, lightY * height)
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

uniform float3 uTextShade;   // per cosa si moltiplicano nuvole, foschia e gocce sotto il testo bianco
uniform float  uTextEnd;     // fin dove arriva quel testo, in altezze di tela (0 = non ce n'e')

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

// Le due ottave medie della forma: insieme alla grande (noise(p)) fanno la forma intera.
float shapeFine(float2 p) {
  return noise(p * 2.03 + float2(13.7, 7.3)) * 0.2857 + noise(p * 4.07 + float2(27.1, 3.9)) * 0.1429;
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

// Da forma a densita'. La soglia e' tarata sulla distribuzione del rumore: con copertura c resta nuvola circa la
// frazione c della fascia. Verso l'orizzonte la soglia sale (le nuvole si fanno rade e piccole) e solo alla fine
// sfumano: niente taglio dritto. Il bordo e' stretto, perche' una nuvola ha un contorno.
float densityOf(float n, float y) {
  float threshold = 0.66 - 0.42 * uCover + smoothstep(0.30, 0.60, y) * 0.3;
  float fade = 1.0 - smoothstep(0.50, 0.64, y);
  return smoothstep(threshold, threshold + 0.1, n) * fade;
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
  // Quanto questo punto sta sotto il testo bianco: 1 fino in fondo alle scritte, poi sfuma (TextOnSky.RELEASE).
  float text = uTextEnd > 0.0 ? 1.0 - smoothstep(uTextEnd, uTextEnd + 0.34, q.y) : 0.0;
  float3 shade = mix(float3(1.0), uTextShade, text);

  // 1) Le nuvole, solo nella fascia alta e solo se ce ne sono.
  if (uCover > 0.001 && q.y < 0.64) {
    float2 seed = float2(uSeed, uSeed * 0.37);
    float2 p = cloudSpace(q + drift) + seed;
    float fine = shapeFine(p);
    float body = noise(p) * 0.5714 + fine;
    float d = densityOf(body + (detail(p) - 0.5) * 0.22, q.y);
    if (d > 0.002) {
      // La luce: si guarda la forma un passo verso l'astro. Dove verso la luce c'e' meno nuvola, la faccia e' illuminata.
      float2 toLight = uLight / uSize.y - q;
      // Addosso all'astro il passo si accorcia fino a zero: se no la direzione si ribalta di colpo e li' nasce una punta d'ombra.
      float2 dir = toLight / max(length(toLight), 0.08);
      float2 pl = cloudSpace(q + drift + dir * 0.03) + seed;
      // Col budget ridotto verso la luce si guarda solo l'ottava grande e si riusano le medie di questo punto.
      float toward = noise(pl) * 0.5714;
      if (uDetail > 4.5) {
        toward += shapeFine(pl);
      } else {
        toward += fine;
      }
      float lit = clamp(0.55 + (body - toward) * 4.0, 0.0, 1.0);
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
      float3 cap = uCloudLit * (1.0 - uHeaderVeil * header * (1.0 - text));
      float band = max(1.0 - smoothstep(0.36, 0.48, q.y), text);
      cloud = mix(cloud, min(cloud, cap), band) * shade;
      float alpha = d * 0.95;
      color = float4(cloud * alpha, alpha);
    }
  }

  // 2) La foschia: un velo che cresce verso l'orizzonte, a bande che vanno col vento (nebbia, pioggia forte).
  if (uHazeAmount > 0.001) {
    float bands = 0.75 + 0.5 * noise(float2((q.x + drift.x) * 1.3, q.y * 6.0 + uSeed));
    float haze = clamp(uHazeAmount * (0.35 + 0.65 * smoothstep(0.15, 1.0, q.y)) * bands, 0.0, 1.0);
    color = color * (1.0 - haze) + float4(uHaze * shade * haze, haze);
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
      color = color * (1.0 - drop) + float4(uDrop * shade * drop, drop);
      color = color * (1.0 - flake) + float4(flake, flake, flake, flake);
    }
  }

  return half4(color);
}
"""
}
