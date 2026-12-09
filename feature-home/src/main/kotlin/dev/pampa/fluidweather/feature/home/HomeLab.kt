package dev.pampa.fluidweather.feature.home

/**
 * Ondata 2c-4a · Le pagine delle funzioni del Laboratorio (`FluidLab`) nella Home. Non sono tessere della griglia
 * ([dev.pampa.fluidweather.core.ui.HomeWidget]): quelle hanno un ordine salvato e sincronizzato, i collegamenti da fuori e
 * i widget del launcher, mentre una funzione in prova si accende e si spegne. Stanno in una sezione loro, in fondo alla
 * griglia, e la loro pagina si apre come le altre: il foglio sul telefono, il pannello di destra sul tablet.
 */
enum class HomeLabPage(val id: String) {
  ACTIVITIES("lab-activities"),
  YESTERDAY("lab-yesterday"),
  WELLBEING("lab-wellbeing"),
  DIARY("lab-diary"),
  ;

  companion object {
    /** La pagina da un id salvato; un id ignoto non apre niente. */
    fun of(id: String?): HomeLabPage? = entries.firstOrNull { it.id == id }
  }
}

/** Ondata 2c-4a · Come le pagine del Laboratorio si aprono, si chiudono e cambiano posto con la rotazione. */
object HomeLabSelection {

  /** Un tocco su una scheda del Laboratorio: col pannello solo apre il foglio, coi due la mette a destra. */
  fun open(state: HomeDetailState, page: HomeLabPage, twoPane: Boolean): HomeDetailState =
    if (twoPane) state.copy(sheet = null, labSheet = null, labPane = page) else state.copy(sheet = null, labSheet = page)

  /**
   * Le funzioni accese adesso: una pagina di una funzione spenta (dal Laboratorio, mentre era aperta) si chiude, e a destra
   * torna la pagina di prima.
   */
  fun restrictTo(state: HomeDetailState, enabled: Set<HomeLabPage>): HomeDetailState = state.copy(
    labSheet = state.labSheet?.takeIf { it in enabled },
    labPane = state.labPane?.takeIf { it in enabled },
  )
}
