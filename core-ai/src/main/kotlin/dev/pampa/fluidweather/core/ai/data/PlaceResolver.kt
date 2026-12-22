package dev.pampa.fluidweather.core.ai.data

import dev.pampa.fluidweather.core.model.Place
import dev.pampa.fluidweather.core.weather.FetchFailureKind
import dev.pampa.fluidweather.core.weather.FoundPlace
import dev.pampa.fluidweather.core.weather.WeatherSnapshot
import dev.pampa.fluidweather.core.weather.WeatherSnapshotRefresher
import dev.pampa.fluidweather.core.weather.failureKindOf
import dev.pampa.fluidweather.core.weather.haversineKm
import dev.pampa.fluidweather.core.weather.placeWords as words
import java.util.Locale
import kotlinx.coroutines.flow.first

/** Un posto con tutto quello che un tool vuole sapere: dove, come si chiama, che istantanea usa. */
data class ResolvedPlace(
  val name: String,
  val region: String?,
  val latitude: Double,
  val longitude: Double,
  val snapshotKey: String,
  val placeId: Long?,
  val isSelected: Boolean,
  val isSaved: Boolean,
  val isGps: Boolean,
  /**
   * Le coordinate vengono da un fix di adesso. Falso quando il GPS non risponde e si ripiega
   * sull'ultima istantanea: e' il posto di un'ora o di un giorno fa, e un giro fatto li' non deve
   * iscrivere previsioni "di qui" alla classifica del barometro.
   */
  val fromFreshFix: Boolean = true,
  val zoneId: String? = null,
) {
  val label: String get() = if (region.isNullOrBlank()) name else "$name, $region"

  /** Le coordinate che viaggiano nel prompt: due decimali, ~1 km, come deciso per la privacy. */
  val roughCoordinates: String get() = "%.2f, %.2f".format(Locale.ROOT, latitude, longitude)
}

/**
 * "Qui", un posto salvato, un posto qualsiasi: il parametro `luogo` di quasi ogni tool passa
 * di qui. La localita' selezionata usa l'istantanea gia' in cache (zero rete); le salvate la
 * loro; un posto nuovo si cerca col geocoding e si scarica al volo **senza** seminare verifiche,
 * cosi' la pagella dei provider resta quella della vita vera dell'utente.
 */
/** Domain IO boundary shared by tools; test doubles return domain records, never provider prose. */
interface WeatherPlaceResolver {
  suspend fun resolve(query: String?, selected: ResolvedPlace? = null): ResolvedPlace?
  suspend fun resolveCoordinates(
    labelHint: String?,
    latitude: Double,
    longitude: Double,
    selected: ResolvedPlace? = null,
  ): ResolvedPlace? {
    if (!latitude.isFinite() || !longitude.isFinite() || latitude !in -90.0..90.0 || longitude !in -180.0..180.0) {
      return null
    }
    val label = PlaceResolver.sanitizeLabelHint(labelHint)
      ?: "%.2f, %.2f".format(Locale.ROOT, latitude, longitude)
    return ResolvedPlace(
      name = label,
      region = null,
      latitude = latitude,
      longitude = longitude,
      snapshotKey = PlaceResolver.adHocKey(latitude, longitude),
      placeId = null,
      isSelected = false,
      isSaved = false,
      isGps = false,
    )
  }
  /** I posti con quel nome; vuoto se non ce ne sono, [PlaceSearchException] se non si e' potuto cercare. */
  suspend fun search(query: String, limit: Int = 5): List<Place>
  suspend fun snapshot(place: ResolvedPlace, maxAgeMillis: Long = PlaceResolver.DEFAULT_MAX_AGE_MILLIS): WeatherSnapshot?

  /**
   * Ondata 2c-4b · L'istantanea del posto **solo dalla cache** (al piu' [maxAgeMillis]), senza nessun giro di rete: per
   * chi ha gia' speso il suo giro e vuole solo rileggere (la timeline di `pioggia_prossime_ore`). Null se non c'e'.
   */
  suspend fun cachedSnapshot(place: ResolvedPlace, maxAgeMillis: Long = PlaceResolver.STALE_MAX_AGE_MILLIS): WeatherSnapshot? = null
}

/** La ricerca non e' riuscita: non si sa se il posto esiste. */
class PlaceSearchException(val offline: Boolean, cause: Throwable) : Exception(cause)

class PlaceResolver(private val sources: AiDataSources) : WeatherPlaceResolver {

  suspend fun selected(): ResolvedPlace? {
    val places = sources.savedLocations.places.first()
    val selectedId = sources.selectedPlaceStore.current()
    val selected = places.firstOrNull { it.id == selectedId } ?: Place.gps()
    return resolvePlace(selected, isSelected = true)
  }

  override suspend fun resolve(query: String?, selected: ResolvedPlace?): ResolvedPlace? {
    val text = query?.trim().orEmpty()
    if (text.isEmpty() || text.lowercase() in HERE_WORDS) return selected ?: selected()
    val places = sources.savedLocations.places.first()
    val selectedId = sources.selectedPlaceStore.current()
    val names = namesIn(text, BEFORE_NAME)
    val asked = names.first().ifEmpty { return null }
    // «Al mare» e' la «Casa al mare» salvata: una frase che comincia cosi' non e' il nome di un altro posto.
    val saved = names.firstNotNullOfOrNull { savedNamed(it, places) }
      ?: if (asked.firstOrNull() in PREPOSITIONS) savedContaining(asked, places) else null
    if (saved != null) return resolvePlace(saved, isSelected = saved.id == selectedId)
    // «Casa», «il mio ufficio», «al mare»: posti dell'utente. Se non li ha salvati la ricerca ne troverebbe altri, a
    // Casablanca o in Romania. Per «il mio ufficio» vale solo un nome uguale per intero («My Tho»).
    val nowhere = names.last().singleOrNull() in HOME || isLandscape(text, names)
    val own = nowhere || asked.any { it in OWN_WORDS }
    // «A Bolzano/Bozen»: due nomi dello stesso posto, al servizio se ne chiede uno.
    val sought = text.substringBefore('/')
    val whole = words(sought)
    val searched = if (nowhere) emptyList() else if (own) listOf(whole) else namesIn(sought, PREPOSITIONS.keys)
    var found: FoundPlace? = null
    var exact: List<String>? = null
    val failure = try {
      for (language in sources.geocodingClient.languages) {
        for (name in searched) {
          val result = find(if (name == whole) sought else spell(name), language).firstOrNull() ?: continue
          val foundName = words(result.place.name)
          val same = foundName == name
          // «Rome city centre» e' Roma, non Rome City nell'Indiana; «Mexico City center» e' Citta' del Messico.
          val shortened = name.dropLast(1) in searched
          // «Milan» e' Milano, ma «nonna» non e' Nonnamgi, in Corea.
          val onlyAlike = foundName.any { it != name.last() && it.startsWith(name.last()) }
          if (!result.isMajor && (shortened || onlyAlike)) continue
          if (same || (!own && found == null)) found = result
          if (same) exact = name
          // Per la frase intera vale anche un nome diverso: «The Hague» e' L'Aia, non la Hague del Dakota.
          if (same || shortened || name == whole) break
        }
        if (found != null) break
      }
      null
    } catch (failed: PlaceSearchException) {
      failed
    }
    // «Cortina» e' la Cortina d'Ampezzo salvata, ma «Milano» non e' Milano Marittima: se la ricerca trova una citta' vera
    // che si chiama proprio cosi', vale lei. Un paesino vince solo su chi ha appena un pezzo di quel nome.
    val ownNames = if (exact == null) names else if (found?.isMajor == true) emptyList() else names.take(names.indexOf(exact) + 1)
    ownNames.firstNotNullOfOrNull { savedContaining(it, places) }?.let { return resolvePlace(it, isSelected = it.id == selectedId) }
    if (failure != null) throw failure
    val place = found?.place ?: return null
    return ResolvedPlace(
      name = place.name,
      region = place.region,
      latitude = place.latitude,
      longitude = place.longitude,
      snapshotKey = adHocKey(place.latitude, place.longitude),
      placeId = null,
      isSelected = false,
      isSaved = false,
      isGps = false,
      zoneId = place.zoneId,
    )
  }

  override suspend fun resolveCoordinates(
    labelHint: String?,
    latitude: Double,
    longitude: Double,
    selected: ResolvedPlace?,
  ): ResolvedPlace? {
    if (!latitude.isFinite() || !longitude.isFinite() || latitude !in -90.0..90.0 || longitude !in -180.0..180.0) {
      return null
    }
    return resolveCoordinatesIn(
      labelHint = labelHint,
      latitude = latitude,
      longitude = longitude,
      selected = selected,
      places = sources.savedLocations.places.first(),
      selectedId = sources.selectedPlaceStore.current(),
      resolveSaved = { place, isSelected -> resolvePlace(place, isSelected) },
      nameFor = { lat, lon -> nameFor(lat, lon) },
    )
  }

  override suspend fun cachedSnapshot(place: ResolvedPlace, maxAgeMillis: Long): WeatherSnapshot? =
    sources.snapshotRefresher.fresh(place.snapshotKey, place.latitude, place.longitude, maxAgeMillis)

  /** Il geocoding grezzo, per i tool che vogliono piu' risultati (cerca_luogo, salva_luogo). */
  override suspend fun search(query: String, limit: Int): List<Place> =
    searching { sources.geocodingClient.search(query) }.take(limit)

  private suspend fun find(query: String, language: String): List<FoundPlace> =
    searching { sources.geocodingClient.find(query, language) }

  private suspend inline fun <T> searching(block: () -> T): T =
    cancellableResult(block).getOrElse { throw PlaceSearchException(offline = failureKindOf(it) == FetchFailureKind.NETWORK, it) }

  /**
   * L'istantanea del posto: quella in cache se ha meno di [maxAgeMillis], altrimenti un giro
   * nuovo. Per i posti al volo il giro non registra previsioni da verificare.
   */
  override suspend fun snapshot(place: ResolvedPlace, maxAgeMillis: Long): WeatherSnapshot? =
    snapshotUntracked(place, maxAgeMillis)

  private suspend fun snapshotUntracked(place: ResolvedPlace, maxAgeMillis: Long): WeatherSnapshot? {
    sources.snapshotRefresher.fresh(place.snapshotKey, place.latitude, place.longitude, maxAgeMillis)?.let { return it }
    return cancellableResult {
      sources.snapshotRefresher.refresh(
        placeKey = place.snapshotKey,
        latitude = place.latitude,
        longitude = place.longitude,
        registerPredictions = when {
          // Posizione ricostruita dall'ultima istantanea: non e' dove e' il telefono adesso.
          place.isGps && !place.fromFreshFix -> false
          place.isSaved || place.isGps -> null
          else -> false
        },
      )
    }.getOrNull() ?: sources.snapshotRefresher.fresh(place.snapshotKey, place.latitude, place.longitude, STALE_MAX_AGE_MILLIS)
  }

  private suspend fun resolvePlace(place: Place, isSelected: Boolean): ResolvedPlace? {
    if (place.isGps) {
      val here = sources.locationProvider.snapshot() ?: sources.snapshotStore.read(WeatherSnapshot.GPS_KEY)?.let {
        return ResolvedPlace(
          name = nameFor(it.latitude, it.longitude) ?: "posizione attuale",
          region = null,
          latitude = it.latitude,
          longitude = it.longitude,
          snapshotKey = WeatherSnapshot.GPS_KEY,
          placeId = Place.GPS_ID,
          isSelected = isSelected,
          isSaved = false,
          isGps = true,
          fromFreshFix = false,
        )
      } ?: return null
      return ResolvedPlace(
        name = nameFor(here.latitude, here.longitude) ?: "posizione attuale",
        region = null,
        latitude = here.latitude,
        longitude = here.longitude,
        snapshotKey = WeatherSnapshot.GPS_KEY,
        placeId = Place.GPS_ID,
        isSelected = isSelected,
        isSaved = false,
        isGps = true,
        // Il fix puo' essere l'ultima posizione nota del sistema, di ore fa: e' ancora "dove sei"
        // per rispondere, ma non per iscrivere il giro alla classifica del barometro.
        fromFreshFix = here.isFreshAt(System.currentTimeMillis()),
      )
    }
    return ResolvedPlace(
      name = place.name,
      region = place.region,
      latitude = place.latitude,
      longitude = place.longitude,
      snapshotKey = WeatherSnapshot.keyFor(place.id),
      placeId = place.id,
      isSelected = isSelected,
      isSaved = true,
      isGps = false,
      zoneId = place.zoneId,
    )
  }

  private suspend fun nameFor(latitude: Double, longitude: Double): String? =
    cancellableResult { sources.placeContext.resolve(latitude, longitude)?.locality }.getOrNull()

  companion object {
    val HERE_WORDS = setOf("qui", "qua", "here", "posizione attuale", "la mia posizione", "current location", "selezionata", "selected")
    const val DEFAULT_MAX_AGE_MILLIS: Long = 30 * 60_000L
    const val STALE_MAX_AGE_MILLIS: Long = 12 * 3_600_000L
    const val COORDINATE_MATCH_KM: Double = 0.5
    private const val MAX_LABEL_CODE_POINTS: Int = 60
    private val CONTROL_AND_FORMAT = Regex("[\\p{Cc}\\p{Cf}]")
    private val LINE_WHITESPACE = Regex("[\\r\\n\\t]+")
    private val MULTI_SPACE = Regex("\\s+")

    private val HOME = setOf("casa", "home")
    private val OWN_WORDS = setOf("mio", "mia", "my")
    private val ARTICLES = setOf("il", "lo", "la", "l", "i", "gli", "le", "the")

    /** Le preposizioni, con l'articolo che portano dentro: «all'Aquila» e' L'Aquila. */
    private val PREPOSITIONS: Map<String, String?> =
      listOf("a", "ad", "in", "di", "da", "su", "at", "to").associateWith { null } +
        listOf("a", "da", "de", "ne", "su").flatMap { root ->
          listOf("l" to "il", "llo" to "lo", "lla" to "la", "ll" to "l", "i" to "i", "gli" to "gli", "lle" to "le")
            .map { (end, article) -> root + end to article }
        }
    private val BEFORE_NAME = OWN_WORDS + ARTICLES + PREPOSITIONS.keys
    private val AFTER_NAME = setOf("mio", "mia", "centro", "citta", "centre", "center", "downtown")
    private val CITY_CENTRE = setOf(listOf("city", "centre"), listOf("city", "center"))

    /** Dopo «al», «in» o «at» non sono il nome di un posto; «a Campagna» e «a Montagna» invece sono due paesi. */
    private val LANDSCAPES = setOf(
      "mare", "spiaggia", "montagna", "campagna", "collina", "lago", "fiume",
      "sea", "seaside", "beach", "mountain", "mountains", "countryside", "hills", "lake", "river",
    )

    /** «Al mare», «in montagna», «at the beach»; anche una parola sola, ma scritta in minuscolo. */
    private fun isLandscape(text: String, names: List<List<String>>): Boolean = names.last().singleOrNull() in LANDSCAPES &&
      (text.first().isLowerCase() && names.first().size == 1 ||
        names.first().dropLast(1).any { it == "in" || it == "at" || it in ARTICLES || PREPOSITIONS[it] != null })

    /**
     * I nomi che una frase puo' voler dire, dal piu' intero al piu' spoglio: «a Milano centro» e' anche «Milano». Si tolgono
     * solo parole di contorno, alla fine e all'inizio ([before]), mai un pezzo di nome: «Milano Marittima» resta com'e'. Per
     * chi cerca nel mondo anche l'articolo e' un pezzo di nome: senza, «La Canea» e' un paese dell'Angola.
     */
    private fun namesIn(text: String, before: Set<String>): List<List<String>> {
      val asked = words(text)
      val place = asked.dropLastWhile { it in AFTER_NAME }
      val places = if (asked.takeLast(2) in CITY_CENTRE) listOf(place, place.dropLast(1)) else listOf(place)
      return (listOf(asked) + places.flatMap { listOf(it) + withoutBefore(it, before) }).distinct()
        .filter { name -> name.any { it !in BEFORE_NAME && it !in AFTER_NAME } }
        .ifEmpty { listOf(asked) }
    }

    private fun withoutBefore(name: List<String>, before: Set<String>): List<List<String>> =
      name.indices.takeWhile { name[it] in before }.flatMap { at ->
        val rest = name.drop(at + 1)
        listOfNotNull(PREPOSITIONS[name[at]]?.let { article -> listOf(article) + rest }, rest)
      }

    private fun spell(name: List<String>): String = name.joinToString(" ").replace(Regex("^l "), "l'")

    /**
     * L'unico posto salvato che si chiama proprio cosi', anche detto con la sua regione («Milano, Lombardia») o senza il suo
     * articolo.
     */
    private fun savedNamed(asked: List<String>, places: List<Place>): Place? {
      fun named(nameOf: (Place) -> List<String>) = places.filter { place ->
        val name = nameOf(place)
        !place.isGps && name.isNotEmpty() && asked.take(name.size) == name &&
          words(place.region.orEmpty()).containsAll(asked.drop(name.size))
      }.singleOrNull()
      return named { words(it.name) } ?: named { words(it.name).dropWhile { word -> word in ARTICLES } }
    }

    /** L'unico posto salvato che ha nel nome, a parole intere e di seguito, quello che e' stato chiesto. */
    private fun savedContaining(asked: List<String>, places: List<Place>): Place? =
      places.filter { !it.isGps && asked in words(it.name).windowed(asked.size) }.singleOrNull()

    /**
     * La logica di [resolveCoordinates], pura cosi' si prova da sola: coordinate fuori scala o non finite → null; un
     * posto salvato entro [COORDINATE_MATCH_KM] → quel posto ([resolveSaved]); il posto selezionato entro la stessa
     * distanza → lui; altrimenti un posto al volo col nome dato ([labelHint] ripulito), o quello del geocoding inverso
     * ([nameFor]), o le coordinate a due decimali (circa 1 km, come nel resto degli strumenti).
     */
    internal suspend fun resolveCoordinatesIn(
      labelHint: String?,
      latitude: Double,
      longitude: Double,
      selected: ResolvedPlace?,
      places: List<Place>,
      selectedId: Long?,
      resolveSaved: suspend (Place, Boolean) -> ResolvedPlace?,
      nameFor: suspend (Double, Double) -> String?,
    ): ResolvedPlace? {
      if (!latitude.isFinite() || !longitude.isFinite() || latitude !in -90.0..90.0 || longitude !in -180.0..180.0) {
        return null
      }
      places.firstOrNull {
        !it.isGps && it.latitude.isFinite() && it.longitude.isFinite() &&
          haversineKm(it.latitude, it.longitude, latitude, longitude) <= COORDINATE_MATCH_KM
      }?.let { return resolveSaved(it, it.id == selectedId) }

      if (selected != null &&
        selected.latitude.isFinite() &&
        selected.longitude.isFinite() &&
        haversineKm(selected.latitude, selected.longitude, latitude, longitude) <= COORDINATE_MATCH_KM
      ) {
        return selected
      }

      val name = sanitizeLabelHint(labelHint)
        ?: nameFor(latitude, longitude)
        ?: "%.2f, %.2f".format(Locale.ROOT, latitude, longitude)
      return ResolvedPlace(
        name = name,
        region = null,
        latitude = latitude,
        longitude = longitude,
        snapshotKey = adHocKey(latitude, longitude),
        placeId = null,
        isSelected = false,
        isSaved = false,
        isGps = false,
      )
    }

    internal fun sanitizeLabelHint(raw: String?): String? {
      if (raw == null) return null
      val cleaned = raw
        .replace(LINE_WHITESPACE, " ")
        .replace(CONTROL_AND_FORMAT, "")
        .replace(MULTI_SPACE, " ")
        .trim()
      if (cleaned.isEmpty()) return null
      if (cleaned.codePointCount(0, cleaned.length) <= MAX_LABEL_CODE_POINTS) return cleaned
      val endOffset = cleaned.offsetByCodePoints(0, MAX_LABEL_CODE_POINTS)
      return cleaned.substring(0, endOffset).trimEnd()
    }

    // Canonical identity from full coordinates, established BEFORE fetching. Never relabel
    // an old ai-* snapshot, whose rounded cell may contain another consulted point.
    fun adHocId(latitude: Double, longitude: Double): Long {
      val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest("${latitude.toBits()}:${longitude.toBits()}".toByteArray())
      return java.nio.ByteBuffer.wrap(digest).long and Long.MAX_VALUE
    }
    fun adHocKey(latitude: Double, longitude: Double): String =
      WeatherSnapshot.keyFor(adHocId(latitude, longitude))
  }
}

internal suspend inline fun <T> cancellableResult(block: () -> T): Result<T> = try {
  Result.success(block())
} catch (e: kotlinx.coroutines.CancellationException) { throw e }
catch (e: Exception) { Result.failure(e) }
