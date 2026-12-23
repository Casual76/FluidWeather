package dev.pampa.fluidweather.core.sensor

import dev.pampa.fluidweather.core.data.LatestActivityStore
import dev.pampa.fluidweather.core.model.ActivityKind

/** L'ultima posizione vale ancora «qui»? Una risposta sola per ciclo, widget, orologio e [LocationBudget]. */
object Whereabouts {

  /** Fin dove vale, se da allora non si e' viaggiato. */
  const val MAX_AGE_MILLIS: Long = 3 * 3_600_000L

  /** Una posizione di dieci minuti vale anche in viaggio; una piu' vecchia no: chi viaggia e' gia' altrove. */
  fun holds(fixedAtMillis: Long, nowMillis: Long, lastInTransitMillis: Long?): Boolean {
    val age = nowMillis - fixedAtMillis
    if (age < -LocationSnapshot.CLOCK_SKEW_MILLIS || age > MAX_AGE_MILLIS) return false
    return age <= LocationSnapshot.FRESH_MAX_AGE_MILLIS || lastInTransitMillis == null || lastInTransitMillis < fixedAtMillis
  }
}

/** Che cosa si sa del movimento del telefono quando si decide se chiedere la posizione. */
data class Movement(
  /** Da quando non lo si vede muovere; null se si muove o non si sa. */
  val stillSinceMillis: Long? = null,
  /** L'ultima volta in auto o in bici. */
  val inTransitMillis: Long? = null,
  /** I sensori non hanno detto niente (Android li zittisce ad app in sfondo): parlano solo le posizioni. */
  val unknown: Boolean = false,
  /** L'ultima volta che si e' mosso di sicuro: anche coi sensori muti lo puo' aver detto il barometro. */
  val movedMillis: Long? = null,
)

/** Il movimento secondo l'ultima misura, per chi non ne fa una sua. */
suspend fun LatestActivityStore.movement(nowMillis: Long): Movement {
  val fresh = current()?.takeIf { nowMillis - it.observedAtMillis <= SamplingEngine.ACTIVITY_FRESHNESS_MILLIS }
  val moved = lastMovedMillis()
  return Movement(
    stillSinceMillis = if (fresh?.kind == ActivityKind.STILL) moved ?: Long.MIN_VALUE else null,
    inTransitMillis = lastInTransitMillis(),
    unknown = fresh == null,
    movedMillis = moved,
  )
}

/**
 * Quanto puo' costare sapere dove si e' quando nessuno lo sta chiedendo: il giro del barometro, la sorveglianza,
 * il ciclo del meteo. Con «Consenti sempre» girano ad app chiusa tutto il giorno, e in sorveglianza ogni minuto:
 * senza una regola ogni passata chiedeva due volte la posizione, col GPS quando la rete taceva.
 *
 * La regola, una sola per tutti ([LocationProvider.routineFix]):
 *  - l'ultima posizione si riusa per [REUSE_MILLIS], e per [STILL_REUSE_MILLIS] se da allora il telefono non si e' mosso;
 *  - altrimenti una domanda sola, alla rete (celle e Wi-Fi: per il meteo basta), mai piu' di una ogni [REUSE_MILLIS]
 *    anche se non risponde;
 *  - il GPS solo se la rete tace e la posizione e' persa, o se manca la quota: al massimo [GPS_PER_DAY] volte al giorno.
 *
 * «Fermo» si guarda a ogni passata per pochi secondi: un viaggio tutto fra due passate non si vede, e il tetto di
 * un'ora e' quanto puo' durare l'errore. Pura: si prova senza Android.
 */
internal object LocationBudget {

  private const val HOUR: Long = 60 * 60_000L

  /** Quanto una posizione vale senza guardare altro; ed e' il passo minimo fra due domande. */
  const val REUSE_MILLIS: Long = 5 * 60_000L

  const val STILL_REUSE_MILLIS: Long = HOUR

  /** Senza sensori: dopo [SETTLED_MILLIS] nello stesso punto si chiede ogni mezz'ora, che e' anche il massimo errore. */
  const val SETTLED_REUSE_MILLIS: Long = 30 * 60_000L
  const val SETTLED_MILLIS: Long = HOUR

  /** Fra la domanda e il giro che la usa passa del tempo: si chiede prima che la posizione scada, non dopo. */
  const val AHEAD_MILLIS: Long = 2 * 60_000L

  /**
   * Fermi ne bastano otto al giorno, una ogni tre ore. Le altre servono a chi viaggia dove la rete non da' la
   * posizione: una ogni otto o dieci minuti, finche' ne restano otto per il resto della giornata.
   */
  const val GPS_PER_DAY: Int = 24
  const val GPS_PER_DAY_IN_TRANSIT: Int = 16

  enum class Answer { REUSE, ASK_NETWORK, ASK_WITH_GPS }

  /** Le domande gia' fatte, riuscite o no, e da quando le posizioni dicono lo stesso punto. */
  data class Past(val askedAtMillis: Long? = null, val gpsAtMillis: List<Long> = emptyList(), val sameSpotSinceMillis: Long? = null)

  /** [fixedAtMillis] e' l'istante dell'ultima posizione. */
  fun decide(nowMillis: Long, fixedAtMillis: Long?, movement: Movement, past: Past): Answer {
    // Un fix dal futuro oltre la tolleranza e' un orologio rotto: non vale.
    val fixedAt = fixedAtMillis?.takeIf { nowMillis - it >= -LocationSnapshot.CLOCK_SKEW_MILLIS }
    if (fixedAt != null) {
      val age = nowMillis - fixedAt
      if (age < REUSE_MILLIS) return Answer.REUSE
      if (age < STILL_REUSE_MILLIS && movement.stillSince(fixedAt)) return Answer.REUSE
      if (settled(nowMillis, fixedAt, movement, past)) return Answer.REUSE
    }
    if (past.askedAtMillis.within(nowMillis, REUSE_MILLIS)) return Answer.REUSE
    val lost = fixedAt == null || !Whereabouts.holds(fixedAt, nowMillis + AHEAD_MILLIS, movement.inTransitMillis) ||
      (nowMillis - fixedAt >= HOUR && !movement.stillSince(fixedAt))
    return if (lost && gpsDue(nowMillis, fixedAt, movement, past)) Answer.ASK_WITH_GPS else Answer.ASK_NETWORK
  }

  /** Senza sensori: le posizioni dicono da un po' lo stesso punto, e l'ultima e' recente. */
  fun settled(nowMillis: Long, fixedAtMillis: Long, movement: Movement, past: Past): Boolean =
    movement.unknown && (movement.movedMillis ?: Long.MIN_VALUE) <= fixedAtMillis && nowMillis - fixedAtMillis < SETTLED_REUSE_MILLIS && past.sameSpotSinceMillis?.let { fixedAtMillis - it >= SETTLED_MILLIS } == true

  /** Se il GPS si puo' accendere adesso: quanto spesso dipende da quanto in fretta la risposta puo' cambiare. */
  fun gpsDue(nowMillis: Long, fixedAtMillis: Long?, movement: Movement, past: Past): Boolean {
    val today = past.gpsAtMillis.count { it.within(nowMillis, 24 * HOUR) }
    if (today >= GPS_PER_DAY) return false
    val overtaken = fixedAtMillis != null && movement.inTransitMillis != null && movement.inTransitMillis >= fixedAtMillis
    val last = past.gpsAtMillis.maxOrNull()
    val every = when {
      overtaken && today < GPS_PER_DAY_IN_TRANSIT -> LocationSnapshot.FRESH_MAX_AGE_MILLIS - AHEAD_MILLIS
      // Non si e' mosso dall'ultima volta: al chiuso il GPS darebbe lo stesso silenzio.
      last != null && movement.stillSince(last) -> Whereabouts.MAX_AGE_MILLIS
      else -> HOUR
    }
    return !last.within(nowMillis, every)
  }

  private fun Movement.stillSince(atMillis: Long): Boolean = stillSinceMillis != null && stillSinceMillis <= atMillis

  private fun Long?.within(nowMillis: Long, span: Long): Boolean = this != null && nowMillis - this in 0 until span
}
