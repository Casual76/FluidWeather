package dev.pampa.fluidweather.wear.contract

import dev.pampa.fluidweather.core.model.UnitPreferences
import dev.pampa.fluidweather.core.model.WeatherKind
import java.time.LocalDate
import kotlinx.serialization.json.*

/** JSON UTF-8 v1. Le chiavi sconosciute non vengono lette, la versione si controlla per prima. */
object WatchWeatherCodec {
  const val MAX_BYTES = 16 * 1024
  private const val MAX_INPUT_BYTES = 64 * 1024
  private const val VERSION = 1

  sealed interface Result
  data class Ok(val value: WatchWeather) : Result
  data class Unsupported(val version: Int) : Result
  data class Unreadable(val reason: String) : Result

  fun encode(weather: WatchWeather): ByteArray {
    // Si misura il JSON vero: anche un solo carattere di controllo può costare sei byte.
    // Si sacrificano prima le descrizioni, poi le istruzioni. Restano evento, area e fonte.
    // Riserva sempre le 20 cifre (segno compreso) di un Long. Anche sul confine dei
    // 16 KiB, azzerare l'ora di invio per l'impronta non deve cambiare i testi scelti.
    val budget = MAX_BYTES - 20 + weather.generatedAtMillis.toString().length
    val bounded = weather.limited()
    val location = bounded.location
    var bytes = bounded.jsonBytes()
    if (location == null || bytes.size <= budget) return bytes
    for (limits in listOf(Limits(300), Limits(48), Limits(48, 120), Limits(32, 64, 96), Limits(16, 32, 48))) {
      bytes = bounded.copy(location = location.copy(alerts = location.alerts.limited(limits))).jsonBytes()
      if (bytes.size <= budget) return bytes
    }
    // Se anche lingua e fuso richiedono escape, si conserva il meteo. Un taglio
    // dell'intero elenco non può diventare una conferma di assenza di allerte.
    return bounded.copy(location = location.copy(alerts = emptyList(), alertsStatus = WatchAlertsStatus.UNAVAILABLE,
      alertsCheckedAtMillis = null, alertsValidUntilMillis = null)).jsonBytes()
  }

  fun decode(bytes: ByteArray): Result {
    if (bytes.isEmpty() || bytes.size > MAX_INPUT_BYTES) return Unreadable("dimensione")
    return try {
      val root = Json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
      val version = root.literal("version")?.intOrNull ?: return Unreadable("versione")
      if (version != VERSION) return Unsupported(version)
      if (bytes.size > MAX_BYTES) return Unreadable("dimensione v1")
      Ok(root.weather().limited())
    } catch (_: Exception) {
      Unreadable("messaggio non valido")
    } catch (_: StackOverflowError) {
      Unreadable("JSON troppo annidato")
    }
  }

  private fun WatchWeather.jsonBytes(): ByteArray = buildJsonObject {
    put("version", VERSION)
    put("generatedAtMillis", generatedAtMillis)
    fetchedAtMillis?.let { put("fetchedAtMillis", it) }
    staleAfterMillis?.let { put("staleAfterMillis", it) }
    put("language", languageTag)
    put("units", buildJsonObject {
      put("temperature", WatchCodes.temperature.encode(units.temperature))
      put("wind", WatchCodes.wind.encode(units.wind))
      put("pressure", WatchCodes.pressure.encode(units.pressure))
      put("precipitation", WatchCodes.precipitation.encode(units.precipitation))
      put("distance", WatchCodes.distance.encode(units.distance))
    })
    put("locationAvailable", locationAvailable)
    if (positionMissed) put("positionMissed", true)
    location?.let { place ->
      place.name?.let { put("name", it) }
      put("zone", place.zoneId)
      put("weatherAvailable", place.weatherAvailable)
      place.current?.let { put("current", it.json()) }
      put("hours", JsonArray(place.hours.map { it.json() }))
      put("days", JsonArray(place.days.map { it.json() }))
      place.nowcast?.let { put("nowcast", it.json()) }
      put("alertsStatus", WatchCodes.alertsStatus.encode(place.alertsStatus))
      place.alertsCheckedAtMillis?.let { put("alertsCheckedAtMillis", it) }
      place.alertsValidUntilMillis?.let { put("alertsValidUntilMillis", it) }
      put("alerts", JsonArray(place.alerts.map { it.json() }))
    }
  }.toString().encodeToByteArray()

  private fun JsonObjectBuilder.measure(key: String, value: Double?) {
    value?.takeIf { it.isFinite() }?.let { put(key, it) }
  }

  private fun WatchCurrent.json() = buildJsonObject {
    measure("temp", temperatureC)
    measure("apparent", apparentC)
    kind?.let { put("kind", WatchCodes.kind.encode(it)) }
    put("night", night)
    measure("min", minC)
    measure("max", maxC)
    measure("wind", windKmh)
    measure("humidity", humidityPercent)
    staleAfterMillis?.let { put("staleAfterMillis", it) }
  }

  private fun WatchHour.json() = buildJsonObject {
    put("at", timestampMillis)
    kind?.let { put("kind", WatchCodes.kind.encode(it)) }
    put("night", night)
    measure("temp", temperatureC)
    measure("rain", rainPercent)
  }

  private fun WatchDay.json() = buildJsonObject {
    put("date", date.toString())
    kind?.let { put("kind", WatchCodes.kind.encode(it)) }
    measure("min", minC)
    measure("max", maxC)
    measure("rain", rainPercent)
  }

  private fun WatchNowcast.json() = buildJsonObject {
    put("at", atMillis)
    percent01?.let { put("p01", it) }
    percent13?.let { put("p13", it) }
    percent36?.let { put("p36", it) }
    put("observed", observed)
    arrivalAtMillis?.let { put("arrival", it) }
    endAtMillis?.let { put("end", it) }
  }

  private fun WatchAlert.json() = buildJsonObject {
    put("event", event)
    put("severity", WatchCodes.severity.encode(severity))
    onsetMillis?.let { put("onset", it) }
    expiresMillis?.let { put("expires", it) }
    area?.let { put("area", it) }
    put("source", source)
    description?.let { put("description", it) }
    instruction?.let { put("instruction", it) }
  }

  private fun JsonObject.literal(key: String) = get(key)?.jsonPrimitive?.takeUnless { it.isString }
  private fun JsonObject.measure(key: String) = literal(key)?.doubleOrNull?.takeIf { it.isFinite() }
  private fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.let {
    require(it.isString)
    it.content
  }
  private fun JsonObject.required(key: String) = requireNotNull(text(key))
  private fun JsonObject.time(key: String) = requireNotNull(literal(key)?.longOrNull)
  private fun JsonObject.flag(key: String) = requireNotNull(literal(key)?.booleanOrNull)
  private fun JsonObject.kind() = text("kind")?.let { WatchCodes.kind.decode(it) ?: WeatherKind.UNKNOWN }
  private fun JsonObject.percent(key: String) = literal(key)?.intOrNull?.coerceIn(0, 100)

  private fun JsonObject.weather(): WatchWeather {
    val units = getValue("units").jsonObject
    val fetched = if ("fetchedAtMillis" in this) time("fetchedAtMillis") else null
    val stale = if ("staleAfterMillis" in this) time("staleAfterMillis") else null
    return WatchWeather(
      generatedAtMillis = time("generatedAtMillis"),
      fetchedAtMillis = fetched,
      staleAfterMillis = stale,
      units = UnitPreferences(
        WatchCodes.temperature.decode(units.required("temperature")) ?: UnitPreferences.METRIC.temperature,
        WatchCodes.wind.decode(units.required("wind")) ?: UnitPreferences.METRIC.wind,
        WatchCodes.pressure.decode(units.required("pressure")) ?: UnitPreferences.METRIC.pressure,
        WatchCodes.precipitation.decode(units.required("precipitation")) ?: UnitPreferences.METRIC.precipitation,
        WatchCodes.distance.decode(units.required("distance")) ?: UnitPreferences.METRIC.distance,
      ),
      languageTag = required("language"),
      location = if (flag("locationAvailable")) location() else null,
      positionMissed = literal("positionMissed")?.booleanOrNull == true,
    )
  }

  private fun JsonObject.location() = WatchLocation(
    name = text("name"),
    zoneId = required("zone"),
    current = if (!flag("weatherAvailable")) null else with(getValue("current").jsonObject) {
      WatchCurrent(measure("temp"), measure("apparent"), kind(), flag("night"),
        measure("min"), measure("max"), measure("wind"), measure("humidity"), literal("staleAfterMillis")?.longOrNull)
    },
    hours = getValue("hours").jsonArray.map {
      with(it.jsonObject) { WatchHour(time("at"), kind(), flag("night"), measure("temp"), measure("rain")) }
    },
    days = getValue("days").jsonArray.take(WatchWeather.MAX_DAYS).map {
      with(it.jsonObject) { WatchDay(LocalDate.parse(required("date")), kind(), measure("min"), measure("max"), measure("rain")) }
    },
    nowcast = get("nowcast")?.jsonObject?.run {
      WatchNowcast(time("at"), percent("p01"), percent("p13"), percent("p36"), flag("observed"),
        literal("arrival")?.longOrNull, literal("end")?.longOrNull)
    },
    alertsStatus = WatchCodes.alertsStatus.decode(required("alertsStatus"))?.takeUnless {
      // La prima v1 senza scadenza conserva il meteo ma non può certificare il controllo.
      it == WatchAlertsStatus.OK && (literal("alertsValidUntilMillis")?.longOrNull == null ||
        literal("alertsCheckedAtMillis")?.longOrNull == null)
    } ?: WatchAlertsStatus.UNAVAILABLE,
    alertsCheckedAtMillis = literal("alertsCheckedAtMillis")?.longOrNull,
    alertsValidUntilMillis = literal("alertsValidUntilMillis")?.longOrNull,
    alerts = getValue("alerts").jsonArray.map {
      with(it.jsonObject) {
        WatchAlert(required("event"), WatchCodes.severity.decode(required("severity")) ?: WatchSeverity.UNKNOWN,
          literal("onset")?.longOrNull, literal("expires")?.longOrNull, text("area"), required("source"),
          text("description"), text("instruction"))
      }
    },
  )
}
