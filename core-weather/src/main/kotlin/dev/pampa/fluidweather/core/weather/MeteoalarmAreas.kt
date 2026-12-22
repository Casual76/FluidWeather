package dev.pampa.fluidweather.core.weather

import java.text.Normalizer

/**
 * Le aree di avviso di Meteoalarm, riconosciute per nome.
 *
 * Perche' non i confini ufficiali (`EMMA_ID`): verificato il 2026-12-21, esistono e si scaricano
 * (gitlab.com/meteoalarm-pm-group/documents), ma non hanno una licenza che permetta di ridistribuirli.
 * I termini di Meteoalarm danno CC BY 4.0 ai soli testi degli avvisi; mappe e dati scaricabili
 * restano di EUMETNET. Col permesso scritto si passa ai confini e questo file sparisce.
 *
 * Il nome vale solo se e' lo stesso, tutto: chi non si riconosce resta «non verificabile».
 */
internal object MeteoalarmAreas {

  /** La lingua in cui il feed di un paese scrive le aree: e' in quella che si chiedono i nomi al geocoder. */
  fun languageFor(countryCode: String): String = when (val country = countryCode.uppercase()) {
    "IT", "FR", "ES", "PT", "DE", "HR", "SK", "PL", "FI", "RO", "NL" -> country.lowercase()
    "AT" -> "de"
    "CZ" -> "cs"
    "DK" -> "da"
    "MD" -> "ro"
    else -> "en"
  }

  /**
   * I nomi con cui cercare un punto fra le aree del suo paese. Il comune vale solo in Germania, dove le aree sono
   * citta' e circondari: altrove porterebbe lontano (Vienne e' un comune dell'Isère e un altro dipartimento). E vale
   * solo se e' davvero quella citta': Neunkirchen vicino a Siegen non e' Neunkirchen nel Saarland.
   */
  fun candidates(
    countryCode: String?,
    region: String?,
    province: String?,
    municipality: String?,
    latitude: Double,
    longitude: Double,
  ): List<String> {
    if (!countryCode.equals("DE", ignoreCase = true)) return listOfNotNull(region, province)
    // Regione e distretto si chiamano spesso come una citta' (Brandenburg, Stuttgart) ma sono cento volte piu'
    // grandi: della provincia si prende solo cio' che si dichiara circondario o citta'.
    val district = province?.takeIf { name -> name.lowercase().split(separators).any { it in germanKinds || it.endsWith("kreis") } }
    val city = municipality?.let { if (isOsterode(district, it)) "Stadt Osterode am Harz" else "Stadt $it" }?.takeIf { name ->
      val twin = words(name) - germanKinds
      twin !in germanTwins || germanTwins[twin]?.let { haversineKm(it.first, it.second, latitude, longitude) <= GermanAreas.TWIN_RADIUS_KM } == true
    }
    // La citta' che da' il nome a un'area e' in quella, anche dentro un circondario che si chiama in un altro modo.
    val own = city?.let { words("DE", it) }?.takeIf { name -> name in known.getValue("DE") && district?.let { words("DE", it) } != name }
    return if (own != null) listOf(city) else listOfNotNull(district, city)
  }

  /** «Herzberg am Harz» nel circondario di Göttingen; l'altra Herzberg sta nel Brandeburgo. */
  private fun isOsterode(district: String?, municipality: String): Boolean =
    district?.let { words("DE", it) } == setOf("gottingen") && words(municipality) - setOf("am", "im", "harz") in osterode

  /** L'area che il controllo di un punto copre, uguale finche' il punto ci resta dentro: dice se un'allerta e' sparita davvero. */
  fun areaOf(countryCode: String, candidates: List<String>): String {
    val names = namesOf(countryCode, candidates)
    return names.filter { it in known[countryCode.uppercase()].orEmpty() }.ifEmpty { names }
      .map { it.sorted().joinToString(" ") }.sorted().joinToString("/", prefix = "${countryCode.uppercase()} ")
  }

  /** [areaDescription] puo' elencare piu' aree; [candidates] sono i nomi amministrativi del punto. */
  fun matches(countryCode: String, areaDescription: String?, candidates: List<String>): Boolean {
    val names = namesOf(countryCode, candidates)
    return areasIn(countryCode, areaDescription).any { it in names }
  }

  /**
   * Se il silenzio del feed vale come «nessuna allerta» per il punto: la sua area e tutte quelle
   * nominate nel feed devono essere fra quelle note del paese. Un nome mai visto potrebbe contenerlo.
   */
  fun canRuleOut(countryCode: String, areaDescriptions: List<String?>, candidates: List<String>): Boolean {
    val areas = known[countryCode.uppercase()] ?: return false
    if (namesOf(countryCode, candidates).none { it in areas }) return false
    return areaDescriptions.all { description -> areasIn(countryCode, description).let { it.isNotEmpty() && it.all(areas::contains) } }
  }

  /** I nomi bilingui («Trentino-Alto Adige/Südtirol») valgono uno per uno; in Polonia serve l'unione dei due livelli. */
  private fun namesOf(countryCode: String, candidates: List<String>): Set<Set<String>> =
    (candidates.flatMap { it.split('/') } + candidates.joinToString(" ")).map { words(countryCode, it) }
      .filterTo(mutableSetOf()) { it.isNotEmpty() }

  private fun areasIn(countryCode: String, description: String?): List<Set<String>> {
    val text = description?.let { grouped[it] ?: it } ?: return emptyList()
    // In Cechia le virgole fra parentesi restringono l'area a pochi comuni: il nome fuori non basta.
    val parts = if ('(' in text) listOf(text) else text.split(',', ';', '|')
    return parts.flatMap { it.split(germanPair) }.map { words(countryCode, it) }.filter { it.isNotEmpty() }
  }

  private fun words(countryCode: String, text: String): Set<String> {
    val words = words(text)
    if (!countryCode.equals("DE", ignoreCase = true)) return words
    val name = words - germanKinds
    // Le due citta' con intorno un circondario separato dallo stesso nome: li' il tipo conta.
    val kind = when {
      name != setOf("leipzig") && name != setOf("rostock") -> null
      "stadt" in words || "hansestadt" in words -> "stadt"
      "kreis" in words || "landkreis" in words -> "kreis"
      else -> null
    }
    return name + setOfNotNull(kind)
  }

  private fun words(name: String): Set<String> =
    Normalizer.normalize(name, Normalizer.Form.NFD).replace(marks, "").lowercase().split(separators)
      .filterTo(mutableSetOf()) { it.isNotBlank() && it !in fillers }

  private val marks = Regex("\\p{M}+")
  private val separators = Regex("[^\\p{L}\\p{N}]+")

  /**
   * Particelle e parole che dicono solo che tipo di area e'. Fuori apposta quelle che distinguono due
   * aree vicine: «Sofia-region» e «Sofia-city», «Innsbruck (Land)» e «Innsbruck (Stadt)».
   */
  private val fillers = setOf(
    "e", "i", "et", "and", "of", "the", "di", "del", "della", "dei", "degli", "de", "du", "des", "do", "da", "d", "l", "la", "le", "les",
    "province", "provincia", "county", "departement", "distrito", "bezirk", "okres", "zupanija",
    "judet", "judetul", "municipiul", "mun", "raionul", "powiat", "wojewodztwo",
  )

  /** «Kreis und Stadt München», «Landkreis Rosenheim», «Kreisfreie Stadt Augsburg»: conta il nome, non il tipo. */
  private val germanKinds = setOf(
    "kreis", "landkreis", "stadt", "stadtkreis", "kreisfreie", "hansestadt", "bundesstadt", "landeshauptstadt",
    "region", "regionalverband", "stadteregion", "städteregion",
  )
  private val germanPair = Regex(" und (?=Stadt )")

  /** Nome -> centro della citta' vera, null se nessuna citta' con quel nome da' il nome all'area. */
  private val germanTwins: Map<Set<String>, Pair<Double, Double>?> = GermanAreas.TWINS.split(", ").associate { entry ->
    val parts = entry.split(' ')
    if (parts.size == 3) words(parts[0]) to (parts[1].toDouble() to parts[2].toDouble()) else words(entry) to null
  }

  private val osterode = GermanAreas.OSTERODE.split(", ").map(::words).toSet()

  private val grouped = mapOf("Paris et Petite Ceinture" to "Paris, Hauts-de-Seine, Seine-Saint-Denis, Val-de-Marne")

  /** Solo i paesi i cui avvisi usano sempre le stesse aree amministrative. */
  private val known: Map<String, Set<Set<String>>> = mapOf(
    "IT" to "Abruzzo, Basilicata, Calabria, Campania, Emilia-Romagna, Friuli Venezia Giulia, Lazio, Liguria, " +
      "Lombardia, Marche, Molise, Piemonte, Puglia, Sardegna, Sicilia, Toscana, Trentino Alto Adige, Umbria, " +
      "Valle d'Aosta, Veneto",
    "FR" to "Ain, Aisne, Allier, Alpes-de-Haute-Provence, Alpes-Maritimes, Ardèche, Ardennes, Ariège, Aube, Aude, " +
      "Aveyron, Bas-Rhin, Bouches-du-Rhône, Calvados, Cantal, Charente, Charente-Maritime, Cher, Corrèze, " +
      "Corse-du-Sud, Côte-d'Or, Côtes-d'Armor, Creuse, Deux-Sèvres, Dordogne, Doubs, Drôme, Essonne, Eure, " +
      "Eure-et-Loir, Finistère, Gard, Gers, Gironde, Haut-Rhin, Haute-Corse, Haute-Garonne, Haute-Loire, " +
      "Haute-Marne, Haute-Saône, Haute-Savoie, Haute-Vienne, Hautes-Alpes, Hautes-Pyrénées, Hauts-de-Seine, " +
      "Hérault, Ille-et-Vilaine, Indre, Indre-et-Loire, Isère, Jura, Landes, Loir-et-Cher, Loire, " +
      "Loire-Atlantique, Loiret, Lot, Lot-et-Garonne, Lozère, Maine-et-Loire, Manche, Marne, Mayenne, " +
      "Meurthe-et-Moselle, Meuse, Morbihan, Moselle, Nièvre, Nord, Oise, Orne, Paris, Pas-de-Calais, " +
      "Puy-de-Dôme, Pyrénées-Atlantiques, Pyrénées-Orientales, Rhône, Saône-et-Loire, Sarthe, Savoie, " +
      "Seine-et-Marne, Seine-Maritime, Seine-Saint-Denis, Somme, Tarn, Tarn-et-Garonne, Territoire de Belfort, " +
      "Val-d'Oise, Val-de-Marne, Var, Vaucluse, Vendée, Vienne, Vosges, Yonne, Yvelines",
    "PT" to "Aveiro, Beja, Braga, Bragança, Castelo Branco, Coimbra, Évora, Faro, Guarda, Leiria, Lisboa, " +
      "Portalegre, Porto, Santarém, Setúbal, Viana do Castelo, Vila Real, Viseu, Madeira - Costa Norte, " +
      "Madeira - Costa Sul, Madeira - Regiões Montanhosas, Madeira - Porto Santo, Açores - Grupo Ocidental, " +
      "Açores - Grupo Central, Açores - Grupo Oriental",
    "BG" to "Blagoevgrad, Burgas, Dobrich, Gabrovo, Haskovo, Kardzhali, Kyustendil, Lovech, Montana, Pazardzhik, " +
      "Pernik, Pleven, Plovdiv, Razgrad, Ruse, Shumen, Silistra, Sliven, Smolyan, Sofia-city, Sofia-region, " +
      "Stara Zagora, Targovishte, Varna, Veliko Tarnovo, Vidin, Vratsa, Yambol",
    "RO" to "Alba, Arad, Argeș, Bacău, Bihor, Bistrița-Năsăud, Botoșani, Brăila, Brașov, București, Buzău, Călărași, " +
      "Caraș-Severin, Cluj, Constanța, Covasna, Dâmbovița, Dolj, Galați, Giurgiu, Gorj, Harghita, Hunedoara, " +
      "Ialomița, Iași, Ilfov, Maramureș, Mehedinți, Mureș, Neamț, Olt, Prahova, Sălaj, Satu Mare, Sibiu, Suceava, " +
      "Teleorman, Timiș, Tulcea, Vâlcea, Vaslui, Vrancea",
    "DE" to GermanAreas.NAMES,
  ).mapValues { (country, names) -> names.split(',').map { words(country, it) }.toSet() }
}
