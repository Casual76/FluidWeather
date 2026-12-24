package dev.pampa.fluidweather.aggiornamento

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLDecoder
import java.net.URLStreamHandler
import java.net.URLStreamHandlerFactory
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Locale
import java.util.function.Function
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/**
 * Il tempo inventato che vedono sia la 2.1.3, mentre riempie il suo archivio, sia l'app di oggi quando lo riapre. Tutto e'
 * funzione dell'istante e del posto: a parita' di ora i due telefoni ricevono le stesse risposte, byte per byte.
 *
 * Questo file e' lo stesso nella worktree della 2.1.3 e qui (`tools/aggiornamento-2.1.3/`): niente classi dell'app.
 */
internal object MeteoFinto {
  const val ORA = 3_600_000L
  const val GIORNO = 24 * ORA

  /** Fin dove arrivano le previsioni: quattro giorni bastano, e l'archivio della prova resta piccolo. */
  private const val GIORNI = 4L

  /**
   * L'aggiornamento: giovedi' 19 novembre 2026, le 10:20 a Bologna, e piove dalle 7. Chi rifa' l'archivio per un telefono vero, dove
   * l'orologio e' quello di oggi, da' un altro giorno con `AGG213_T0`, sempre alle 09:20 UTC; le prove di qui valgono solo per questo.
   */
  val T0: Long = Instant.parse(System.getenv("AGG213_T0")?.ifBlank { null } ?: "2026-11-19T09:20:00Z").toEpochMilli()
  private val MEZZANOTTE_T0: Long = T0 / GIORNO * GIORNO

  /** Le piogge su Bologna, in UTC. L'ultima, quella in corso, si puo' spostare. */
  private val PIOGGE_PASSATE: List<LongRange> = (1..12).map { n ->
    val da = MEZZANOTTE_T0 - n * 3 * GIORNO + ((n * 5) % 17) * ORA
    da..(da + (3 + n % 4) * ORA)
  }
  val PIOGGIA_DI_OGGI: LongRange = (MEZZANOTTE_T0 + 6 * ORA)..(MEZZANOTTE_T0 + 14 * ORA)
  @Volatile var oggi: LongRange? = PIOGGIA_DI_OGGI

  /** Millimetri l'ora quando piove: sotto 2 e' pioggia, sopra 7 e' forte. */
  @Volatile var intensita: Double = 1.4

  const val ID_ALLERTA = "2.49.0.1.380.0.1.FINTA.20261119"

  // --- Il tempo vero ---

  private fun onda(t: Long, periodoOre: Double, fase: Double = 0.0) = sin(2 * PI * ((t - MEZZANOTTE_T0).toDouble() / ORA / periodoOre + fase))

  fun mslHpa(t: Long, sud: Boolean = false): Double =
    1016.0 + 7.0 * onda(t, 131.0, if (sud) 0.4 else 0.1) + 2.5 * onda(t, 41.0) + 0.6 * onda(t, 12.0, 0.2)

  fun gradi(t: Long, sud: Boolean = false): Double =
    if (sud) 21.0 + 5.0 * onda(t, 24.0, 0.05) else 9.0 + 4.0 * onda(t, 24.0, -0.35) + 2.0 * onda(t, 170.0)

  /** Quanta pioggia e' caduta su Bologna fra due istanti. */
  fun pioggiaMm(da: Long, a: Long, sud: Boolean = false): Double {
    if (sud) return 0.0
    return (PIOGGE_PASSATE + listOfNotNull(oggi)).sumOf { p -> max(0L, minOf(a, p.last) - maxOf(da, p.first)).toDouble() / ORA * intensita }
  }

  /** La pressione che legge un telefono a [quota] metri, col suo errore di fabbrica. */
  fun stazioneHpa(t: Long, quota: Double, errore: Double = ERRORE_DEL_SENSORE): Double {
    val kelvin = gradi(t) + 273.15
    return mslHpa(t) * (1 - 0.0065 * quota / (kelvin + 0.0065 * quota)).pow(5.257) + errore
  }
  const val ERRORE_DEL_SENSORE = -1.35

  /** Il terreno sotto un posto, come lo dice Open-Meteo: Bologna, la collina sopra Bologna, Bolzano, Sydney. */
  fun terreno(latitudine: Double): Double = when {
    latitudine < 0 -> 20.0
    latitudine > 46 -> 262.0
    latitudine < 44.45 -> 285.0
    else -> 54.0
  }

  /** Se falso, i quarti d'ora di adesso sono asciutti anche quando l'ora dice pioggia: piove «probabilmente», non si vede piovere. */
  @Volatile var quartiBagnati = true

  // --- Quello che ne dicono i servizi ---

  private fun scarto(modello: String): Double = (modello.hashCode() % 1000) / 1000.0

  /** La previsione di [modello], fatta [adesso], dell'ora che finisce a [t]: piu' e' lontana e piu' sbaglia. */
  private fun valore(variabile: String, t: Long, passo: Long, sud: Boolean, modello: String, adesso: Long): Double {
    val s = scarto(modello)
    val anticipo = max(0L, t - adesso).toDouble() / ORA
    val errore = s * (0.3 + anticipo * 0.03) + 0.02 * anticipo * onda(t, 17.0, s)
    val mm = pioggiaMm(t - passo, t, sud) * (1 + 0.25 * s)
    return when (variabile) {
      "temperature_2m", "apparent_temperature" -> gradi(t, sud) + if (modello.isEmpty()) 0.0 else 0.4
      "relative_humidity_2m" -> 72.0
      "dew_point_2m" -> 4.0
      "pressure_msl" -> mslHpa(t, sud) + errore * 0.6
      "surface_pressure" -> mslHpa(t, sud) - 6.5
      "precipitation", "rain" -> mm
      "precipitation_probability" -> if (mm > 0) 88.0 + (s * 8).toInt() else 6.0
      "cloud_cover" -> if (mm > 0) 100.0 else 45.0 + (4 * onda(t, 33.0)).toInt() * 10 + (s * 10).toInt()
      "wind_speed_10m" -> 9.0 + (4 * onda(t, 24.0)).toInt()
      "wind_direction_10m" -> 90.0
      "wind_gusts_10m" -> 18.0
      "cape" -> 0.0
      "uv_index" -> max(0.0, 2.2 * onda(t, 24.0, -0.25))
      "visibility" -> 21_000.0
      "weather_code" -> if (mm > 2.0) 65.0 else if (mm > 0) 61.0 else 2.0
      "is_day" -> 1.0
      else -> 12.0
    }
  }

  /** Un decimale, come i servizi veri; due per la pioggia, che ne ha bisogno. */
  private fun n(x: Double) = String.format(Locale.ROOT, if (x > 0 && x < 1) "%.2f" else "%.1f", x)

  private fun interroga(url: String): Map<String, String> = url.substringAfter('?', "").split('&').filter { '=' in it }
    .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

  private fun openMeteo(url: String, adesso: Long): String {
    val q = interroga(url)
    val sud = (q["latitude"]?.substringBefore(',')?.toDoubleOrNull() ?: 0.0) < 0
    val zona = when { q["timezone"] == "auto" -> if (sud) "Australia/Sydney" else "Europe/Rome"; else -> q["timezone"] ?: "GMT" }
    val modelli = q["models"]?.split(',').orEmpty()
    val oraPiena = adesso / ORA * ORA
    val da: Long
    val fine: Long
    if ("start_date" in q) {
      da = LocalDate.parse(q["start_date"]).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
      fine = LocalDate.parse(q["end_date"]).plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() - ORA
    } else {
      val oggiLa = Instant.ofEpochMilli(adesso).atZone(ZoneId.of(if (zona == "GMT") "UTC" else zona)).toLocalDate()
      val mezzanotte = { giorno: LocalDate -> giorno.atStartOfDay(ZoneId.of(if (zona == "GMT") "UTC" else zona)).toInstant().toEpochMilli() }
      da = q["past_hours"]?.let { oraPiena - it.toLong() * ORA } ?: mezzanotte(oggiLa.minusDays(q["past_days"]?.toLong() ?: 0L))
      fine = q["forecast_hours"]?.let { oraPiena + it.toLong() * ORA } ?: (mezzanotte(oggiLa.plusDays(minOf(GIORNI, q["forecast_days"]?.toLong() ?: 7L))) - ORA)
    }
    val ore = (da..fine step ORA).toList()
    val out = StringBuilder("{\"latitude\":${q["latitude"]},\"longitude\":${q["longitude"]},\"elevation\":${terreno(q["latitude"]?.toDoubleOrNull() ?: 0.0)},\"timezone\":\"$zona\"")
    q["current"]?.let { chiesti ->
      val t = adesso / 900_000L * 900_000L
      out.append(",\"current\":{\"time\":${t / 1000},\"interval\":900")
      chiesti.split(',').forEach { out.append(",\"$it\":${n(if (it == "precipitation" && !quartiBagnati) 0.0 else valore(it, t, 900_000L, sud, "", adesso))}") }
      out.append('}')
    }
    q["hourly"]?.let { chieste ->
      out.append(",\"hourly\":{\"time\":[").append(ore.joinToString(",") { "${it / 1000}" }).append(']')
      for (variabile in chieste.split(',')) for (modello in modelli.ifEmpty { listOf("") }) {
        val nome = if (modelli.size > 1) "${variabile}_$modello" else variabile
        out.append(",\"$nome\":[").append(ore.joinToString(",") { n(valore(variabile, it, ORA, sud, modello, adesso)) }).append(']')
      }
      out.append('}')
    }
    q["minutely_15"]?.let { chieste ->
      val quarto = 900_000L
      val t = adesso / quarto * quarto
      val quarti = (-(q["past_minutely_15"]?.toLong() ?: 0L) until (q["forecast_minutely_15"]?.toLong() ?: 8L)).map { t + it * quarto }
      out.append(",\"minutely_15\":{\"time\":[").append(quarti.joinToString(",") { "${it / 1000}" }).append(']')
      chieste.split(',').forEach { v -> out.append(",\"$v\":[").append(quarti.joinToString(",") { n(if (quartiBagnati) valore(v, it, quarto, sud, modelli.firstOrNull().orEmpty(), adesso) else 0.0) }).append(']') }
      out.append('}')
    }
    return out.append('}').toString()
  }

  /** MET Norway: la pioggia della riga e' quella dell'ora che comincia li', non di quella che finisce. */
  private fun metNorway(url: String, adesso: Long): String {
    val sud = (interroga(url)["lat"]?.toDoubleOrNull() ?: 0.0) < 0
    val righe = (0 until GIORNI * 24).joinToString(",") { i ->
      val t = adesso / ORA * ORA + i * ORA
      fun v(nome: String) = n(valore(nome, t, ORA, sud, "met", adesso))
      val mm = valore("precipitation", t + ORA, ORA, sud, "met", adesso)
      """{"time":"${Instant.ofEpochMilli(t)}","data":{"instant":{"details":{"air_temperature":${v("temperature_2m")},"relative_humidity":${v("relative_humidity_2m")},""" +
        """"air_pressure_at_sea_level":${v("pressure_msl")},"cloud_area_fraction":${v("cloud_cover")},"wind_speed":${n(valore("wind_speed_10m", t, ORA, sud, "met", adesso) / 3.6)},"wind_from_direction":90.0}},""" +
        """"next_1_hours":{"summary":{"symbol_code":"${if (mm > 0) "rain" else "partlycloudy_day"}"},"details":{"precipitation_amount":${n(mm)}}}}}"""
    }
    return """{"type":"Feature","properties":{"meta":{"updated_at":"${Instant.ofEpochMilli(adesso)}"},"timeseries":[$righe]}}"""
  }

  private fun meteoalarm(): String {
    val da = Instant.ofEpochMilli(MEZZANOTTE_T0)
    val a = Instant.ofEpochMilli(MEZZANOTTE_T0 + GIORNO)
    return """<?xml version="1.0" encoding="UTF-8"?>
<feed xmlns="http://www.w3.org/2005/Atom" xmlns:cap="urn:oasis:names:tc:emergency:cap:1.2"><id>finto</id><title>MeteoAlarm Italy (finto)</title>
<entry><id>$ID_ALLERTA</id><title>Yellow Rain Warning issued for Italy - Emilia-Romagna</title><cap:identifier>$ID_ALLERTA</cap:identifier><cap:areaDesc>Emilia-Romagna</cap:areaDesc><cap:event>Yellow Rain Warning</cap:event><cap:severity>Moderate</cap:severity><cap:status>Actual</cap:status><cap:message_type>Alert</cap:message_type><cap:sent>$da</cap:sent><cap:effective>$da</cap:effective><cap:onset>$da</cap:onset><cap:expires>$a</cap:expires></entry>
</feed>"""
  }

  private const val MANIFESTO = """{"app":{"id":"fluidweather","packageName":"dev.pampa.fluidweather"},"engine":{"schema":1,"flags":{"ai_assistant":true}}}"""

  /** La risposta di un servizio all'ora [adesso], o nulla se quel servizio qui non c'e'. */
  fun risposta(url: String, adesso: Long): String? = when {
    "api.met.no" in url -> metNorway(url, adesso)
    "ensemble-api" in url -> null
    "open-meteo.com" in url && "geocoding" !in url -> openMeteo(url, adesso)
    "feeds.meteoalarm.org" in url && url.endsWith("italy") -> meteoalarm()
    "manifest.json" in url -> MANIFESTO
    else -> null
  }
}

/**
 * La rete finta, attaccata sotto `URL.openConnection`: cosi' girano gli `EngineHttp` veri delle due versioni. Java accetta una
 * fabbrica sola per processo, e Robolectric carica questa classe una volta per ogni configurazione: la fabbrica e' della prima
 * che arriva, e chi risponde sta fra le proprieta' del sistema, che sono di tutti. Da spenta passa la mano alla rete vera.
 */
internal object ReteFinta {
  private const val INSTALLATA = "fluidweather.prove.rete.installata"
  private const val CHI_RISPONDE = "fluidweather.prove.rete"
  @Volatile private var meteo: (String) -> String? = { null }
  @Volatile private var adesso: () -> Long = { 0L }
  val chieste: MutableList<String> = Collections.synchronizedList(mutableListOf())
  @Volatile var spenta = false

  fun accendi(adesso: () -> Long, risposte: (String) -> String?) {
    val comuni = System.getProperties()
    synchronized(comuni) {
      if (comuni.put(INSTALLATA, "si") == null) URL.setURLStreamHandlerFactory(Fabbrica(listOf("https", "http").associateWith { URL("$it://localhost/") }))
    }
    this.adesso = adesso
    meteo = risposte
    spenta = false
    chieste.clear()
    comuni[CHI_RISPONDE] = Function<URL, URLConnection> { Risposta(it) }
  }

  fun spegni() {
    System.getProperties().remove(CHI_RISPONDE)
  }

  /** [vere]: indirizzi nati prima della fabbrica, e chi nasce da loro eredita la rete vera. */
  private class Fabbrica(private val vere: Map<String, URL>) : URLStreamHandlerFactory {
    override fun createURLStreamHandler(protocollo: String): URLStreamHandler? {
      val vera = vere[protocollo] ?: return null
      return object : URLStreamHandler() {
        override fun getDefaultPort(): Int = if (protocollo == "https") 443 else 80
        override fun openConnection(u: URL): URLConnection {
          @Suppress("UNCHECKED_CAST")
          val finta = System.getProperties()[CHI_RISPONDE] as Function<URL, URLConnection>?
          return finta?.apply(u) ?: URL(vera, u.toExternalForm()).openConnection()
        }
      }
    }
  }

  private class Risposta(url: URL) : HttpURLConnection(url) {
    private val testo: ByteArray? by lazy {
      if (spenta) throw IOException("senza rete")
      chieste += url.toString()
      meteo(url.toString())?.toByteArray()
    }
    private val intestazioni: List<Pair<String?, String>> by lazy {
      val data = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(adesso()).atOffset(ZoneOffset.UTC))
      val codice = if (testo != null) "200 OK" else "404 Not Found"
      listOf(null to "HTTP/1.1 $codice", "Date" to data, "Content-Type" to "application/json")
    }

    override fun connect() = Unit
    override fun disconnect() = Unit
    override fun usingProxy() = false
    override fun getResponseCode(): Int = if (testo != null) 200 else 404
    override fun getInputStream(): InputStream = ByteArrayInputStream(testo ?: throw IOException("404"))
    override fun getErrorStream(): InputStream? = if (testo == null) ByteArrayInputStream(ByteArray(0)) else null
    override fun getContentLengthLong(): Long = testo?.size?.toLong() ?: 0L
    override fun getHeaderField(nome: String): String? = intestazioni.firstOrNull { it.first.equals(nome, ignoreCase = true) }?.second
    override fun getHeaderFieldKey(n: Int): String? = intestazioni.getOrNull(n)?.first
    override fun getHeaderField(n: Int): String? = intestazioni.getOrNull(n)?.second
  }
}
