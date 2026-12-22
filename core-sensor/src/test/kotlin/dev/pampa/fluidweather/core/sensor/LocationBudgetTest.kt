package dev.pampa.fluidweather.core.sensor

import dev.pampa.fluidweather.core.sensor.LocationBudget.Answer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Quando vale la pena chiedere la posizione, e a chi. */
class LocationBudgetTest {
  private val minute = 60_000L
  private val now = 1_781_517_600_000L
  private fun ago(minutes: Int) = now - minutes * minute

  /** Tutto in minuti fa; null = mai (o in movimento, per [stillSince]). */
  private fun decide(
    fix: Int?,
    stillSince: Int? = null,
    transit: Int? = null,
    asked: Int? = null,
    gps: List<Int> = emptyList(),
    sameSpot: Int? = null,
    silent: Boolean = false,
  ) = LocationBudget.decide(
    now, fix?.let(::ago), Movement(stillSince?.let(::ago), transit?.let(::ago), silent),
    LocationBudget.Past(asked?.let(::ago), gps.map(::ago), sameSpot?.let(::ago)),
  )

  @Test fun `una posizione di pochi minuti si riusa sempre`() {
    assertEquals(Answer.REUSE, decide(fix = 0))
    assertEquals(Answer.REUSE, decide(fix = 4))
    assertEquals(Answer.ASK_NETWORK, decide(fix = 5))
  }

  @Test fun `da fermi vale un'ora, ma solo se nel frattempo non ci si e' mossi`() {
    assertEquals(Answer.REUSE, decide(fix = 59, stillSince = 90))
    assertEquals(Answer.REUSE, decide(fix = 59, stillSince = 59))
    assertEquals("si e' mosso dopo quel fix, anche se adesso e' fermo", Answer.ASK_NETWORK, decide(fix = 59, stillSince = 20))
    assertEquals("un'ora, poi si chiede alla rete", Answer.ASK_NETWORK, decide(fix = 60, stillSince = 90))
  }

  @Test fun `una domanda senza risposta non si ripete subito`() {
    assertEquals(Answer.REUSE, decide(fix = 30, asked = 4))
    assertEquals(Answer.REUSE, decide(fix = null, asked = 0))
    assertEquals(Answer.ASK_NETWORK, decide(fix = 30, asked = 5))
  }

  @Test fun `il GPS solo se si e' persi, e una volta l'ora`() {
    assertEquals(Answer.ASK_NETWORK, decide(fix = 59, asked = 10))
    assertEquals(Answer.ASK_WITH_GPS, decide(fix = 61, asked = 10))
    assertEquals(Answer.ASK_NETWORK, decide(fix = 200, asked = 10, gps = listOf(59)))
    assertEquals(Answer.ASK_WITH_GPS, decide(fix = 200, asked = 10, gps = listOf(60)))
    assertEquals(Answer.ASK_WITH_GPS, decide(fix = null))
    // Fermo sul tavolo quella di tre ore fa vale ancora, e al chiuso il GPS direbbe lo stesso silenzio di prima.
    assertEquals(Answer.ASK_NETWORK, decide(fix = 178, stillSince = 300))
    assertEquals(Answer.ASK_WITH_GPS, decide(fix = 179, stillSince = 300))
    assertEquals(Answer.ASK_NETWORK, decide(fix = 300, stillSince = 300, gps = listOf(170)))
    assertEquals("nel frattempo si e' mosso", Answer.ASK_WITH_GPS, decide(fix = 300, stillSince = 100, gps = listOf(170)))
  }

  @Test fun `una posizione superata da un viaggio e' persa, e il GPS la cerca subito`() {
    assertEquals("fresca vale anche in auto", Answer.ASK_NETWORK, decide(fix = 8, transit = 7))
    assertEquals("scadrebbe prima della fine del giro", Answer.ASK_WITH_GPS, decide(fix = 9, transit = 8))
    assertEquals("il viaggio era prima", Answer.ASK_NETWORK, decide(fix = 11, transit = 12))
    assertEquals(Answer.ASK_WITH_GPS, decide(fix = 15, transit = 14, gps = listOf(15)))
    assertEquals("se non risponde non si insiste", Answer.ASK_NETWORK, decide(fix = 15, transit = 14, gps = listOf(7)))
  }

  @Test fun `in un giorno il GPS si accende al massimo ventiquattro volte`() {
    val trip = (1..15).map { it * 15 }
    assertEquals(Answer.ASK_WITH_GPS, decide(fix = 15, transit = 14, gps = trip))
    // Finite le sedici del viaggio resta una all'ora: serve ancora a chi arriva.
    assertEquals(Answer.ASK_NETWORK, decide(fix = 15, transit = 14, gps = trip + 240))
    assertEquals(Answer.ASK_WITH_GPS, decide(fix = 90, transit = 80, gps = trip.map { it + 60 } + 330))
    val all = (1..24).map { it * 59 }
    assertEquals(Answer.ASK_NETWORK, decide(fix = 400, gps = all))
    assertEquals("quelle di ieri non contano", Answer.ASK_WITH_GPS, decide(fix = 400, gps = all.map { it + 60 }))
  }

  @Test fun `coi sensori muti parlano le posizioni`() {
    assertEquals(Answer.REUSE, decide(fix = 29, sameSpot = 89, silent = true))
    assertEquals(Answer.ASK_NETWORK, decide(fix = 30, sameSpot = 90, silent = true))
    assertEquals("arrivato da poco: potrebbe ripartire", Answer.ASK_NETWORK, decide(fix = 15, sameSpot = 74, silent = true))
    assertEquals("si muove, e lo si vede", Answer.ASK_NETWORK, decide(fix = 15, sameSpot = 600))
  }

  @Test fun `un orologio spostato indietro non blocca le domande`() {
    assertEquals(Answer.ASK_WITH_GPS, decide(fix = -30, asked = -30, gps = listOf(-30)))
    assertEquals("pochi minuti avanti sono tolleranza", Answer.REUSE, decide(fix = -3))
  }

  @Test fun `una regola sola dice se la posizione e' ancora qui`() {
    fun holds(fix: Int, transit: Int?) = Whereabouts.holds(ago(fix), now, transit?.let(::ago))
    assertTrue(holds(180, null))
    assertFalse(holds(181, null))
    assertTrue(holds(180, 181))
    assertFalse(holds(180, 180))
    assertTrue(holds(10, 0))
    assertFalse(holds(11, 0))
    assertFalse("un fix dal futuro e' un orologio rotto", holds(-6, null))
  }

  @Test fun `chi gira da solo chiede alla rete, e il GPS e' una seconda scelta`() {
    val all = setOf(LocationPlan.FUSED, LocationPlan.NETWORK, LocationPlan.GPS)
    fun stages(enabled: Set<String>, fine: Boolean = true, gps: Boolean) = LocationPlan.routineStages(enabled, fine, gps).map { it.providers }
    assertEquals(listOf(listOf(LocationPlan.NETWORK)), stages(all, gps = false))
    assertEquals(listOf(listOf(LocationPlan.NETWORK), listOf(LocationPlan.FUSED, LocationPlan.GPS)), stages(all, gps = true))
    // Senza provider di rete anche «fused» accende il GPS: vale lo stesso tetto.
    assertEquals(emptyList<List<String>>(), stages(all - LocationPlan.NETWORK, gps = false))
    assertEquals(listOf(listOf(LocationPlan.NETWORK), listOf(LocationPlan.FUSED)), stages(all, fine = false, gps = true))
    // La quota la da' solo il GPS, e solo col permesso preciso.
    assertEquals(listOf(listOf(LocationPlan.GPS)), LocationPlan.altitudeStages(all, true).map { it.providers })
    assertTrue(LocationPlan.altitudeStages(all, false).isEmpty())
  }
}
