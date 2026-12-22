package dev.pampa.fluidweather.core.sensor

/**
 * Quanto puo' costare sapere dove si e' quando nessuno lo sta chiedendo: il giro del barometro, la sorveglianza,
 * il ciclo del meteo. Con «Consenti sempre» girano ad app chiusa tutto il giorno, e in sorveglianza ogni minuto:
 * senza una regola ogni passata chiedeva due volte la posizione, col GPS quando la rete taceva.
 *
 * La regola, una sola per tutti ([LocationProvider.routineFix]):
 *  - l'ultima posizione si riusa per [REUSE_MILLIS], e per [STILL_REUSE_MILLIS] se da allora il telefono non si e' mosso;
 *  - altrimenti una domanda sola, alla rete (celle e Wi-Fi: per il meteo basta), mai piu' di una ogni [REUSE_MILLIS]
 *    anche se non risponde;
 *  - il GPS solo se da [GPS_EVERY_MILLIS] non c'e' una posizione, e al massimo una volta ogni [GPS_EVERY_MILLIS].
 *
 * «Fermo» si guarda a ogni passata per pochi secondi: un viaggio tutto fra due passate non si vede, e il tetto di
 * un'ora e' quanto puo' durare l'errore. Pura: si prova senza Android.
 */
internal object LocationBudget {

  /** Quanto una posizione vale senza guardare altro; ed e' il passo minimo fra due domande. */
  const val REUSE_MILLIS: Long = 5 * 60_000L

  const val STILL_REUSE_MILLIS: Long = 60 * 60_000L

  const val GPS_EVERY_MILLIS: Long = 60 * 60_000L

  enum class Answer { REUSE, ASK_NETWORK, ASK_WITH_GPS }

  /**
   * [fixedAtMillis] e' l'istante dell'ultima posizione; [stillSinceMillis] da quando non si vede il telefono muoversi,
   * null se si sta muovendo o non si sa; [askedAtMillis] e [gpsAtMillis] le ultime domande, riuscite o no.
   */
  fun decide(
    nowMillis: Long,
    fixedAtMillis: Long?,
    stillSinceMillis: Long?,
    askedAtMillis: Long?,
    gpsAtMillis: Long?,
  ): Answer {
    fun within(atMillis: Long?, span: Long) = atMillis != null && nowMillis - atMillis in 0 until span
    // Un fix dal futuro oltre la tolleranza e' un orologio rotto: non vale.
    val age = fixedAtMillis?.let { nowMillis - it }?.takeIf { it >= -LocationSnapshot.CLOCK_SKEW_MILLIS }
    if (age != null && age < REUSE_MILLIS) return Answer.REUSE
    if (age != null && age < STILL_REUSE_MILLIS && stillSinceMillis != null && stillSinceMillis <= fixedAtMillis) return Answer.REUSE
    if (within(askedAtMillis, REUSE_MILLIS)) return Answer.REUSE
    val lost = age == null || age >= GPS_EVERY_MILLIS
    return if (lost && !within(gpsAtMillis, GPS_EVERY_MILLIS)) Answer.ASK_WITH_GPS else Answer.ASK_NETWORK
  }
}
