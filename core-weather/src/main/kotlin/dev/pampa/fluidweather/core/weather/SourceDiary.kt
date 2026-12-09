package dev.pampa.fluidweather.core.weather

import dev.pampa.fluidweather.core.model.DayComparisons
import dev.pampa.fluidweather.core.model.RainEventVerification
import dev.pampa.fluidweather.core.model.RainNormInput
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Un giorno del diario: chi ci ha preso di più (null = pari, o troppo pochi casi per dirlo). */
data class DiaryDay(
  val date: LocalDate,
  val winnerId: String?,
  /** Le domande appaiate di quel giorno (giro e finestra uguali per tutte le fonti in gara). */
  val cases: Int,
  /** Quante fonti erano in gara. */
  val sources: Int,
  /** Nessuna domanda di quel giorno è finita bagnata: niente da premiare, il giorno non ha un vincitore. */
  val dry: Boolean = false,
)

/** Un periodo del diario (7 o 30 giorni): le vittorie per fonte e chi è in testa. */
data class DiaryPeriod(
  val days: Int,
  /** I giorni con abbastanza casi per essere giudicati (vinti da qualcuno o pari). */
  val judgedDays: Int,
  /** Le vittorie per fonte (solo i giorni con un vincitore). */
  val wins: Map<String, Int>,
  /** Chi ha vinto più giorni; null se due fonti sono appaiate in testa o se i dati sono pochi. */
  val leaderId: String?,
  /** Sotto la soglia di giorni decisi: si dice «ancora pochi dati» e non si fa una classifica. */
  val fewData: Boolean,
) {
  val decidedDays: Int get() = wins.values.sum()
}

/** «5 giorni di fila»: la serie più recente di vittorie della stessa fonte. */
data class DiaryStreak(
  val providerId: String,
  val days: Int,
  /** Vero se la serie arriva a oggi o a ieri: altrimenti è una serie passata. */
  val current: Boolean,
)

/** Il diario «Chi ci ha preso, per te». */
data class SourceDiary(
  val week: DiaryPeriod,
  val month: DiaryPeriod,
  val streak: DiaryStreak?,
  /** I giorni giudicati, dal più recente. */
  val days: List<DiaryDay>,
)

/**
 * Ondata 2c-4a · Il diario delle fonti della pioggia, **dove sei tu**: dai giudizi della classifica pioggia
 * ([RainEventVerification], la verità del pannello o le osservazioni locali), solo le previsioni emesse entro
 * [NEAR_KM] dal posto.
 *
 * - **Un giorno, una gara.** Per ogni giorno locale si prendono le domande (giro e finestra) a cui hanno risposto tutte
 *   le fonti regolari di quel giorno (presenti in almeno [PRESENCE] delle domande): stesse domande per tutti, come nella
 *   classifica. Vince il Brier medio più basso; un distacco sotto [TIE_BRIER] o sotto il [TIE_RELATIVE] del Brier del
 *   primo è un pari. Un giorno senza nessuna domanda finita bagnata non ha un vincitore ([DiaryDay.dry]): nel secco
 *   «vincerebbe» la fonte più secca senza aver previsto niente. Sotto [MIN_DAY_CASES] domande il giorno non si giudica.
 * - **In gara** il barometro del telefono e i provider; non i riferimenti («sempre 0%», climatologia), non le ombre, non i
 *   giudici.
 * - **Piccoli campioni.** Sotto [MIN_DECIDED_WEEK] giorni decisi in 7 giorni (o [MIN_DECIDED_MONTH] in 30) il periodo dice
 *   «ancora pochi dati» e nessuno è in testa.
 * - **Le serie** contano i giorni di calendario consecutivi vinti dalla stessa fonte; un giorno pari o senza dati la
 *   interrompe. Si mostrano da [MIN_STREAK] giorni.
 */
object SourceDiaries {

  const val NEAR_KM: Double = 25.0
  const val MIN_DAY_CASES: Int = 6
  const val TIE_BRIER: Double = 0.002

  /** Il distacco minimo relativo al Brier del primo: sotto il 10% è un pari. */
  const val TIE_RELATIVE: Double = 0.10
  const val PRESENCE: Double = 0.8
  const val MIN_DECIDED_WEEK: Int = 3
  const val MIN_DECIDED_MONTH: Int = 7
  const val MIN_STREAK: Int = 2

  fun build(
    verifications: List<RainEventVerification>,
    nowMillis: Long,
    zone: ZoneId,
    latitude: Double,
    longitude: Double,
  ): SourceDiary {
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val firstDay = today.minusDays(MONTH_DAYS - 1L)
    val near = verifications.filter { v ->
      val p = v.prediction
      p.probability.isFinite() &&
        inCompetition(p.providerId) &&
        haversineKm(p.latitude, p.longitude, latitude, longitude) <= NEAR_KM
    }
    val byDay = near.groupBy { Instant.ofEpochMilli(it.prediction.issuedAtMillis).atZone(zone).toLocalDate() }
    val days = byDay
      .filterKeys { it in firstDay..today }
      .mapNotNull { (date, rows) -> judgeDay(date, rows) }
      .sortedByDescending { it.date }
    return SourceDiary(
      week = period(days, today, WEEK_DAYS, MIN_DECIDED_WEEK),
      month = period(days, today, MONTH_DAYS, MIN_DECIDED_MONTH),
      streak = streak(days, today),
      days = days,
    )
  }

  private const val WEEK_DAYS: Int = 7
  private const val MONTH_DAYS: Int = 30

  /** In gara: il barometro e i provider; fuori i riferimenti, le ombre e i giudici della verità. */
  private fun inCompetition(id: String): Boolean {
    val kind = RainBoard.kindOf(id)
    return (kind == RainRowKind.BAROMETER || kind == RainRowKind.PROVIDER) && id !in ProviderWindowPop.JUDGE_PROVIDER_IDS
  }

  private data class Question(val roundId: Long, val window: String)

  private fun judgeDay(date: LocalDate, rows: List<RainEventVerification>): DiaryDay? {
    val byQuestion = rows.groupBy { Question(it.prediction.roundId, it.prediction.window) }
    val questions = byQuestion.keys
    if (questions.size < MIN_DAY_CASES) return null
    // Le fonti regolari: presenti in quasi tutte le domande del giorno. Una fonte a tratti resta fuori dalla gara invece
    // di ridurre le domande comuni a quelle poche in cui c'era.
    val bySource = rows.groupBy { it.prediction.providerId }
    val regular = bySource.filter { (_, own) ->
      own.map { Question(it.prediction.roundId, it.prediction.window) }.toSet().size >= PRESENCE * questions.size
    }.keys
    if (regular.size < 2) return null
    val common = questions.filter { q -> byQuestion.getValue(q).map { it.prediction.providerId }.toSet().containsAll(regular) }
    if (common.size < MIN_DAY_CASES) return null
    val commonSet = common.toSet()
    // Un giorno senza pioggia non ha niente da premiare: fra chi diceva 3% e chi 10% «vincerebbe» la fonte più secca,
    // che non ha previsto niente. Si giudica solo un giorno con almeno una domanda finita bagnata.
    if (common.none { q -> byQuestion.getValue(q).any { it.rained } }) {
      return DiaryDay(date, null, common.size, regular.size, dry = true)
    }
    val brier = regular.associateWith { id ->
      bySource.getValue(id)
        .filter { Question(it.prediction.roundId, it.prediction.window) in commonSet }
        .distinctBy { Question(it.prediction.roundId, it.prediction.window) }
        .map { v ->
          val outcome = if (v.rained) 1.0 else 0.0
          (v.prediction.probability.coerceIn(0.0, 1.0) - outcome).let { it * it }
        }
        .average()
    }
    val ranked = brier.entries.sortedWith(compareBy<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
    // Il pari è relativo al Brier del primo: un distacco sotto il [TIE_RELATIVE] (o sotto [TIE_BRIER]) non decide niente.
    val margin = maxOf(TIE_BRIER, TIE_RELATIVE * ranked[0].value)
    val winner = ranked[0].takeIf { ranked[1].value - it.value >= margin }?.key
    return DiaryDay(date, winner, common.size, regular.size)
  }

  private fun period(days: List<DiaryDay>, today: LocalDate, length: Int, minDecided: Int): DiaryPeriod {
    val from = today.minusDays(length - 1L)
    val inside = days.filter { it.date in from..today }
    val wins = inside.mapNotNull { it.winnerId }.groupingBy { it }.eachCount()
    val decided = wins.values.sum()
    val fewData = decided < minDecided
    val top = wins.entries.sortedByDescending { it.value }
    val leader = when {
      fewData || top.isEmpty() -> null
      top.size > 1 && top[0].value == top[1].value -> null
      else -> top[0].key
    }
    return DiaryPeriod(length, inside.size, wins, leader, fewData)
  }

  private fun streak(days: List<DiaryDay>, today: LocalDate): DiaryStreak? {
    val latest = days.firstOrNull { it.winnerId != null } ?: return null
    val winner = latest.winnerId!!
    val byDate = days.associateBy { it.date }
    var count = 0
    var date = latest.date
    while (byDate[date]?.winnerId == winner) {
      count++
      date = date.minusDays(1)
    }
    if (count < MIN_STREAK) return null
    return DiaryStreak(winner, count, current = !latest.date.isBefore(today.minusDays(1)))
  }
}

/**
 * Ondata 2c-4a · La norma della pioggia dalla climatologia locale già presente, senza rete: le ore bagnate che un giorno
 * di questa stagione ha di solito, qui. È la somma, sulle 24 ore del giorno locale, della probabilità climatologica che
 * la finestra di un'ora («0-1h») finisca bagnata: il numero atteso di ore con almeno 0,2 mm.
 */
object RainNorms {

  /** La finestra della climatologia che misura un'ora. */
  const val HOUR_WINDOW: String = "0-1h"

  /**
   * [rateAt] è la probabilità climatologica che l'ora che comincia a quell'istante sia bagnata. Null se manca anche una
   * sola ora del giorno o se i casi sono meno di [dev.pampa.fluidweather.core.model.DayComparisons.MIN_NORM_SAMPLES].
   */
  fun input(
    rateAt: (Long) -> Double?,
    samples: Int,
    nowMillis: Long,
    zone: ZoneId,
  ): RainNormInput? {
    if (samples < DayComparisons.MIN_NORM_SAMPLES) return null
    val date = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
    val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
    var total = 0.0
    var t = start
    while (t < end) {
      val rate = rateAt(t)?.takeIf { it.isFinite() && it in 0.0..1.0 } ?: return null
      total += rate
      t += 3_600_000L
    }
    return RainNormInput(typicalWetHours = total, samples = samples)
  }
}
