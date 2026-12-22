package dev.pampa.fluidweather.core.sensor

import android.content.Context
import android.location.Address
import android.location.Geocoder
import dev.pampa.fluidweather.core.model.WeatherPoint
import java.util.Locale

/**
 * Il geocoder del telefono, l'unico punto da cui passa. Non e' sul telefono: e' un servizio in rete (di solito di Google),
 * quindi riceve le coordinate arrotondate come i servizi meteo. Cento metri non cambiano il comune.
 *
 * Blocca il filo di chi chiama: va usato fuori dal principale.
 */
object PhoneGeocoder {

  fun address(context: Context, latitude: Double, longitude: Double, locale: Locale): Address? {
    val (lat, lon) = WeatherPoint.round(latitude, longitude)
    @Suppress("DEPRECATION")
    return Geocoder(context, locale).getFromLocation(lat, lon, 1)?.firstOrNull()
  }

  /** Il nome del posto da mostrare, nella lingua del telefono. */
  fun placeName(context: Context, latitude: Double, longitude: Double): String? =
    address(context, latitude, longitude, Locale.getDefault())?.let { it.locality ?: it.subAdminArea ?: it.adminArea }
}
