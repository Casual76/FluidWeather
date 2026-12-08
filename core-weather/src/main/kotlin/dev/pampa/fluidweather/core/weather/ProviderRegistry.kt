package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.strings.R

/**
 * Dove un provider vale davvero. Le scatole sono deliberatamente strette: interrogare AROME a
 * Tokyo non e' "piu' dati", e' rumore con un costo.
 */
sealed interface Coverage {
  fun contains(latitude: Double, longitude: Double): Boolean

  data object Global : Coverage {
    override fun contains(latitude: Double, longitude: Double) = true
  }

  data class Box(
    val minLatitude: Double,
    val maxLatitude: Double,
    val minLongitude: Double,
    val maxLongitude: Double,
  ) : Coverage {
    override fun contains(latitude: Double, longitude: Double) =
      latitude in minLatitude..maxLatitude && longitude in minLongitude..maxLongitude
  }
}

/**
 * La riga del registro: tutto quello che serve a decidere se e come interrogare un provider,
 * dichiarato in un posto solo. La licenza e l'attribuzione stanno qui perche' sono parte del
 * contratto, non note a pie' di pagina.
 */
data class ProviderDescriptor(
  val id: String,
  val label: String,
  val coverage: Coverage,
  val requiresKey: Boolean,
  val horizonHours: Int,
  /** Cosa porta di suo: il motivo per cui sta nella costellazione (risorsa, fase 17). */
  val whyRes: Int,
  val attribution: String,
)

/**
 * La costellazione dichiarativa del piano: mondiali e regionali insieme, keyless di default,
 * premium solo con chiave dell'utente. I modelli nazionali passano da Open-Meteo (un solo stile
 * di client, molte fisiche diverse); MET Norway e NWS parlano in proprio.
 *
 * SMHI e' rimasto fuori: il suo endpoint open-data risponde 404 (verificato 2026-09-01) e la
 * Scandinavia e' comunque casa di MET Norway.
 */
object ProviderRegistry {

  const val OPEN_METEO = "open-meteo"
  const val OPEN_METEO_ICON = "open-meteo-icon"
  const val OPEN_METEO_ICON_2I = "open-meteo-icon-2i"
  const val OPEN_METEO_ICON_D2 = "open-meteo-icon-d2"
  const val OPEN_METEO_ECMWF = "open-meteo-ecmwf"
  const val OPEN_METEO_ECMWF_AIFS = "open-meteo-ecmwf-aifs"
  const val OPEN_METEO_GFS = "open-meteo-gfs"
  const val OPEN_METEO_AROME = "open-meteo-arome"
  const val OPEN_METEO_JMA = "open-meteo-jma"
  const val MET_NORWAY = "met-norway"
  const val NWS = "nws"
  const val OPENWEATHERMAP = "openweathermap"
  const val METEOSOURCE = "meteosource"

  val all: List<ProviderDescriptor> = listOf(
    ProviderDescriptor(
      id = OPEN_METEO,
      label = "Open-Meteo",
      coverage = Coverage.Global,
      requiresKey = false,
      // Dieci giorni: e' il best_match che regge il widget Giornaliero del piano.
      horizonHours = 10 * 24,
      whyRes = R.string.provider_why_open_meteo,
      attribution = "Weather data by Open-Meteo.com (CC BY 4.0)",
    ),
    ProviderDescriptor(
      id = OPEN_METEO_ICON,
      label = "DWD ICON",
      coverage = Coverage.Global,
      requiresKey = false,
      horizonHours = 7 * 24,
      whyRes = R.string.provider_why_icon,
      attribution = "Weather data by Open-Meteo.com / DWD (CC BY 4.0)",
    ),
    ProviderDescriptor(
      id = OPEN_METEO_ICON_2I,
      label = "ItaliaMeteo ICON-2I",
      coverage = Coverage.Box(35.0, 48.0, 5.5, 19.5),
      requiresKey = false,
      horizonHours = 3 * 24,
      whyRes = R.string.provider_why_icon_2i,
      attribution = "Weather data by Open-Meteo.com / ItaliaMeteo ARPAE (CC BY 4.0)",
    ),
    ProviderDescriptor(
      id = OPEN_METEO_ICON_D2,
      label = "DWD ICON-D2",
      coverage = Coverage.Box(43.2, 58.0, -3.5, 20.5),
      requiresKey = false,
      horizonHours = 2 * 24,
      whyRes = R.string.provider_why_icon_d2,
      attribution = "Weather data by Open-Meteo.com / DWD (CC BY 4.0)",
    ),
    ProviderDescriptor(
      id = OPEN_METEO_ECMWF,
      label = "ECMWF IFS",
      coverage = Coverage.Global,
      requiresKey = false,
      horizonHours = 7 * 24,
      whyRes = R.string.provider_why_ecmwf,
      attribution = "Weather data by Open-Meteo.com / ECMWF (CC BY 4.0)",
    ),
    ProviderDescriptor(
      id = OPEN_METEO_ECMWF_AIFS,
      label = "ECMWF AIFS",
      coverage = Coverage.Global,
      requiresKey = false,
      horizonHours = 7 * 24,
      whyRes = R.string.provider_why_ecmwf_aifs,
      attribution = "Weather data by Open-Meteo.com / ECMWF AIFS (CC BY 4.0)",
    ),
    ProviderDescriptor(
      id = OPEN_METEO_GFS,
      label = "NOAA GFS",
      coverage = Coverage.Global,
      requiresKey = false,
      horizonHours = 7 * 24,
      whyRes = R.string.provider_why_gfs,
      attribution = "Weather data by Open-Meteo.com / NOAA (CC BY 4.0)",
    ),
    ProviderDescriptor(
      id = OPEN_METEO_AROME,
      label = "Météo-France AROME",
      // Il dominio AROME: Francia e vicini — copre anche il nord-ovest italiano.
      coverage = Coverage.Box(37.5, 55.4, -12.0, 16.0),
      requiresKey = false,
      horizonHours = 3 * 24,
      whyRes = R.string.provider_why_arome,
      attribution = "Weather data by Open-Meteo.com / Météo-France (CC BY 4.0)",
    ),
    ProviderDescriptor(
      id = OPEN_METEO_JMA,
      label = "JMA",
      coverage = Coverage.Box(20.0, 50.0, 120.0, 150.0),
      requiresKey = false,
      horizonHours = 7 * 24,
      whyRes = R.string.provider_why_jma,
      attribution = "Weather data by Open-Meteo.com / JMA (CC BY 4.0)",
    ),
    ProviderDescriptor(
      id = MET_NORWAY,
      label = "MET Norway",
      coverage = Coverage.Global,
      requiresKey = false,
      horizonHours = 9 * 24,
      whyRes = R.string.provider_why_met_norway,
      attribution = "Weather data from MET Norway (NLOD/CC BY 4.0)",
    ),
    ProviderDescriptor(
      id = NWS,
      label = "NWS",
      coverage = Coverage.Box(24.0, 50.0, -125.0, -66.0),
      requiresKey = false,
      horizonHours = 7 * 24,
      whyRes = R.string.provider_why_nws,
      attribution = "Weather data from the US National Weather Service",
    ),
    ProviderDescriptor(
      id = OPENWEATHERMAP,
      label = "OpenWeatherMap",
      coverage = Coverage.Global,
      requiresKey = true,
      horizonHours = 5 * 24,
      whyRes = R.string.provider_why_owm,
      attribution = "Weather data by OpenWeatherMap",
    ),
    ProviderDescriptor(
      id = METEOSOURCE,
      label = "Meteosource",
      coverage = Coverage.Global,
      requiresKey = true,
      horizonHours = 24,
      whyRes = R.string.provider_why_meteosource,
      attribution = "Weather data by Meteosource",
    ),
  )

  /** I provider che vale la pena interrogare per QUESTO punto, con QUESTE chiavi. */
  fun available(
    latitude: Double,
    longitude: Double,
    keys: Map<String, String>,
  ): List<ProviderDescriptor> = all.filter { descriptor ->
    descriptor.coverage.contains(latitude, longitude) &&
      (!descriptor.requiresKey || !keys[descriptor.id].isNullOrBlank())
  }

  /**
   * Se un provider restituisce nelle prime ore esattamente gli stessi dati di un altro provider
   * regionale esplicito gia' presente nella stessa ora (es. `icon_seamless` usa `icon_d2` nelle
   * prime 48 h dentro il dominio D2), indica l'id che lo sostituisce senza doppio conteggio.
   */
  fun supersededByWhenPresent(providerId: String): String? = when (providerId) {
    OPEN_METEO_ICON -> OPEN_METEO_ICON_D2
    else -> null
  }

  /**
   * Meta-aggregatori che selezionano automaticamente uno dei modelli gia' interrogati
   * (`best_match` su Open-Meteo): utili oltre l'orizzonte dei regionali (giorni 8-10) o in fallback,
   * ma non fonti fisiche indipendenti quando sono gia' presenti almeno due modelli espliciti.
   */
  fun isMetaAggregator(providerId: String): Boolean = providerId == OPEN_METEO

  /**
   * Famiglia di modelli distinti che condividono pero' le stesse analisi iniziali (es. ECMWF IFS
   * fisico e ECMWF AIFS neurale): in fusione la somma dei pesi di famiglia viene attenuata per
   * non sbilanciare la media verso un solo centro meteo.
   */
  fun correlatedFamily(providerId: String): String? = when (providerId) {
    OPEN_METEO_ECMWF, OPEN_METEO_ECMWF_AIFS -> "ecmwf"
    else -> null
  }
}
