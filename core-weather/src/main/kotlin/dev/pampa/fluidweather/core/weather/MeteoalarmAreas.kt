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

  /** [areaDescription] puo' elencare piu' aree; [candidates] sono i nomi amministrativi del punto. */
  fun matches(areaDescription: String?, candidates: List<String>): Boolean {
    val names = namesOf(candidates)
    return areasIn(areaDescription).any { it in names }
  }

  /**
   * Se il silenzio del feed vale come «nessuna allerta» per il punto: la sua area e tutte quelle
   * nominate nel feed devono essere fra quelle note del paese. Un nome mai visto potrebbe contenerlo.
   */
  fun canRuleOut(countryCode: String, areaDescriptions: List<String?>, candidates: List<String>): Boolean {
    val areas = known[countryCode.uppercase()] ?: return false
    if (namesOf(candidates).none { it in areas }) return false
    return areaDescriptions.all { description -> areasIn(description).let { it.isNotEmpty() && it.all(areas::contains) } }
  }

  /** I nomi bilingui («Trentino-Alto Adige/Südtirol») valgono uno per uno; in Polonia serve l'unione dei due livelli. */
  private fun namesOf(candidates: List<String>): Set<Set<String>> =
    (candidates.flatMap { it.split('/') } + candidates.joinToString(" ")).map(::words).filterTo(mutableSetOf()) { it.isNotEmpty() }

  private fun areasIn(description: String?): List<Set<String>> {
    val text = description?.let { grouped[it] ?: it } ?: return emptyList()
    // In Cechia le virgole fra parentesi restringono l'area a pochi comuni: il nome fuori non basta.
    val parts = if ('(' in text) listOf(text) else text.split(',', ';', '|')
    return parts.map(::words).filter { it.isNotEmpty() }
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
  ).mapValues { (_, names) -> names.split(',').map(::words).toSet() }
}
