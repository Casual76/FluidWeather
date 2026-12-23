package dev.pampa.fluidweather.core.ui

import androidx.compose.ui.graphics.Color
import dev.antigravity.fluidengine.ui.glass.backdrop.RuntimeShader
import dev.pampa.fluidweather.core.model.DayPhase
import dev.pampa.fluidweather.core.model.WeatherKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ondata 2c-2 · Il legame fra la sorgente AGSL e Kotlin. Lo shader non si compila sul computer, quindi cio' che li
 * tiene insieme si prova leggendo la sorgente: le uniform dichiarate sono esattamente quelle che il disegno scrive (nome
 * e numero di componenti, altrimenti Android lancia a meta' disegno), il periodo del tempo e' lo stesso dei due lati,
 * la sorgente e' ASCII (il compilatore di Android 13 non ha bisogno d'altro, e nessuna codifica puo' tradirla), e la
 * deriva delle nuvole va dove dice Kotlin.
 */
class LiveSkyShaderContractTest {

  private val source = LiveSkyShader.SOURCE

  @Test
  fun `la sorgente AGSL e' solo ASCII`() {
    val offending = source.withIndex().firstOrNull { it.value.code >= 128 }
    assertTrue("carattere non ASCII ${offending?.value} alla posizione ${offending?.index}", source.all { it.code < 128 })
  }

  @Test
  fun `il periodo del tempo e' lo stesso nello shader e in Kotlin`() {
    val period = Regex("""const\s+float\s+PERIOD\s*=\s*([0-9.]+)\s*;""").find(source)?.groupValues?.get(1)?.toFloat()
    assertEquals(LiveSkyClock.PERIOD_SECONDS, period)
  }

  @Test
  fun `il disegno scrive tutte e sole le uniform della sorgente, con le loro componenti`() {
    val declarations = Regex("""(?m)^\s*uniform\s+(\w+)\s+(\w+)\s*;""").findAll(source).toList()
    // Nessuna dichiarazione sfugge alla lettura (per esempio un `layout(color)` o un tipo nuovo).
    assertEquals(Regex("""\buniform\b""").findAll(source).count(), declarations.size)
    val declared = declarations.associate { it.groupValues[2] to components(it.groupValues[1]) }

    val shader = RecordingShader()
    val from = uniforms(WeatherKind.CLEAR)
    val to = uniforms(WeatherKind.HEAVY_SNOW)
    LiveSkyShader.write(shader, from, to, t = 0.4f, sceneSeconds = 130f, cloudShift = 0.2f, seed = 3f, width = 1080f, height = 2400f)

    assertEquals(declared, shader.written)
    // Ognuna una volta sola per fotogramma.
    assertEquals(declared.size, shader.calls)
    // E i nomi costanti di Kotlin sono tutti nella sorgente.
    assertTrue(declared.keys.containsAll(shader.written.keys))
  }

  @Test
  fun `il tempo scritto e' quello del periodo, la luce sta dove il Canvas disegna l'astro`() {
    val shader = RecordingShader()
    val u = uniforms(WeatherKind.PARTLY_CLOUDY)
    LiveSkyShader.write(shader, u, u, t = 1f, sceneSeconds = 125f, cloudShift = 0f, seed = 1f, width = 1000f, height = 2000f)
    assertEquals(5f, shader.values.getValue(LiveSkyShader.TIME)[0], 1e-3f)
    val light = shader.values.getValue(LiveSkyShader.LIGHT)
    assertEquals(u.lightX * 1000f, light[0], 1e-3f)
    assertEquals(CelestialPainter.screenY(u.lightY, 1000f, 2000f) * 2000f, light[1], 1e-3f)
  }

  @Test
  fun `a meta' fra due tempi il disegno ha la stessa ombra dietro il testo di chi la prova`() {
    val (a, b) = uniforms(WeatherKind.CLOUDY) to uniforms(WeatherKind.THUNDERSTORM)
    val shader = RecordingShader()
    LiveSkyShader.write(shader, a, b, t = 0.5f, sceneSeconds = 0f, cloudShift = 0f, seed = 1f, width = 1000f, height = 2000f)
    val shade = LiveSkyUniforms.lerp(a, b, 0.5f).textShade
    listOf(shade.red, shade.green, shade.blue).zip(shader.values.getValue(LiveSkyShader.TEXT_SHADE).toList()) { tried, drawn -> assertEquals(tried, drawn, 5e-3f) }
  }

  @Test
  fun `la fine delle nuvole e il tratto accanto al testo hanno gli stessi numeri in Kotlin`() {
    listOf(
      "float closed = smoothstep(0.62, 0.86, uCover);", "float far = smoothstep(0.28, 0.85, q.y);", "smoothstep(0.34, 0.86 + 0.34 * closed, q.y + ",
      "float release = mix(0.34, 0.2,", "max(uText.x - q.x, q.x - uText.y) / 0.22",
    ).forEach { assertTrue(it, it in source) }
    val open = uniforms(WeatherKind.PARTLY_CLOUDY)
    val shut = uniforms(WeatherKind.CLOUDY)
    // Col cielo aperto le nuvole finiscono prima del fondo, e molto prima si diradano; una coltre arriva all'orizzonte.
    assertEquals(0f, open.cloudReach(0.86f), 1e-3f)
    assertTrue(open.cloudReach(0.7f) < 0.5f && open.cloudReach(0.3f) == 1f)
    assertTrue(shut.cloudReach(1f) > 0.05f)
    // Lunga e senza gradini: il passo piu' ripido e' un quinto in un ventesimo di tela.
    for (u in listOf(open, shut)) for (y in 0..19) assertTrue(u.cloudReach(y / 20f) - u.cloudReach((y + 1) / 20f) < 0.21f)
  }

  @Test
  fun `una deriva che cresce porta le nuvole a destra, come la pioggia e il Canvas`() {
    // La sorgente: le nuvole e le bande di foschia si leggono nel rumore in q + drift, con drift = -shift.
    val drift = Regex("""float2\s+drift\s*=\s*float2\(\s*(-?)\s*uCloudShift\s*\*\s*aspect\s*,\s*0\.0\s*\)""").find(source)
    assertTrue("manca la deriva nella sorgente", drift != null)
    assertTrue(Regex("""cloudSpace\(\s*q\s*\+\s*drift\s*\)""").containsMatchIn(source))
    assertTrue(Regex("""\(\s*q\.x\s*\+\s*drift\.x\s*\)""").containsMatchIn(source))
    val sign = if (drift!!.groupValues[1] == "-") -1f else 1f
    // Un dettaglio del rumore nel punto n si vede dove q.x + drift = n, cioe' in q.x = n - drift.
    fun screenX(noiseX: Float, shift: Float): Float = noiseX - sign * shift * ASPECT
    assertTrue(screenX(1f, shift = 0.1f) > screenX(1f, shift = 0f))
    // Con vento calmo la deriva e' positiva: verso destra, come i cumuli del Canvas.
    assertTrue(LiveSkyWind.Calm.cloudDrift > 0f)
  }

  private fun components(type: String): Int = when (type) {
    "float", "half", "int" -> 1
    "float2", "half2", "int2" -> 2
    "float3", "half3", "int3" -> 3
    "float4", "half4", "int4" -> 4
    else -> error("tipo di uniform non previsto: $type")
  }

  private fun uniforms(kind: WeatherKind): LiveSkyUniforms {
    val state = SkyState(DayPhase.DAY, kind, null, 43.8, 11.2, sunAltitudeDegrees = 30.0).forRendering()
    return LiveSkyUniforms.of(
      SkyPalette.sky(state),
      state,
      CelestialBody(CelestialBody.Kind.SUN, 0.4f, 0.2f, 1f, true, 30.0),
      190.0,
      LiveSkyWindPolicy.of(20.0, 35.0, 250.0),
      SceneQuality.FULL,
    )
  }

  /** Uno shader finto che ricorda nomi, componenti e valori scritti. */
  private class RecordingShader : RuntimeShader {
    val written = linkedMapOf<String, Int>()
    val values = linkedMapOf<String, FloatArray>()
    var calls = 0

    private fun record(name: String, vararg v: Float) {
      written[name] = v.size
      values[name] = v
      calls++
    }

    override fun setFloatUniform(name: String, value: Float) = record(name, value)
    override fun setFloatUniform(name: String, value1: Float, value2: Float) = record(name, value1, value2)
    override fun setFloatUniform(name: String, value1: Float, value2: Float, value3: Float) = record(name, value1, value2, value3)
    override fun setFloatUniform(name: String, value1: Float, value2: Float, value3: Float, value4: Float) =
      record(name, value1, value2, value3, value4)
    override fun setFloatUniform(name: String, values: FloatArray) = record(name, *values)
    override fun setIntUniform(name: String, value: Int) = record(name, value.toFloat())
    override fun setIntUniform(name: String, value1: Int, value2: Int) = record(name, value1.toFloat(), value2.toFloat())
    override fun setIntUniform(name: String, value1: Int, value2: Int, value3: Int) =
      record(name, value1.toFloat(), value2.toFloat(), value3.toFloat())
    override fun setIntUniform(name: String, value1: Int, value2: Int, value3: Int, value4: Int) =
      record(name, value1.toFloat(), value2.toFloat(), value3.toFloat(), value4.toFloat())
    override fun setIntUniform(name: String, values: IntArray) = record(name, *values.map { it.toFloat() }.toFloatArray())
    override fun setColorUniform(name: String, color: Color) = record(name, color.red, color.green, color.blue, color.alpha)
  }

  private companion object {
    const val ASPECT = 0.45f
  }
}
