package dev.pampa.fluidweather.core.sensor

import dev.pampa.fluidweather.core.sensor.LocationBudget.Answer
import org.junit.Assert.assertEquals
import org.junit.Test

/** Quando vale la pena chiedere la posizione, e a chi. */
class LocationBudgetTest {
  private val minute = 60_000L
  private val now = 1_781_517_600_000L

  /** Tutto in minuti fa; null = mai (o in movimento, per [stillSince]). */
  private fun decide(fix: Int?, stillSince: Int? = null, asked: Int? = null, gps: Int? = null) = LocationBudget.decide(
    now, fix?.let { now - it * minute }, stillSince?.let { now - it * minute }, asked?.let { now - it * minute }, gps?.let { now - it * minute },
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
    assertEquals(Answer.ASK_WITH_GPS, decide(fix = 60, stillSince = 90))
  }

  @Test fun `una domanda senza risposta non si ripete subito`() {
    assertEquals(Answer.REUSE, decide(fix = 30, asked = 4))
    assertEquals(Answer.REUSE, decide(fix = null, asked = 0))
    assertEquals(Answer.ASK_NETWORK, decide(fix = 30, asked = 5))
  }

  @Test fun `il GPS solo se si e' persi da un'ora, e una volta l'ora`() {
    assertEquals(Answer.ASK_NETWORK, decide(fix = 59, asked = 10))
    assertEquals(Answer.ASK_WITH_GPS, decide(fix = 61, asked = 10))
    assertEquals(Answer.ASK_NETWORK, decide(fix = 200, asked = 10, gps = 59))
    assertEquals(Answer.ASK_WITH_GPS, decide(fix = 200, asked = 10, gps = 60))
    assertEquals(Answer.ASK_WITH_GPS, decide(fix = null))
  }

  @Test fun `un orologio spostato indietro non blocca le domande`() {
    assertEquals(Answer.ASK_WITH_GPS, decide(fix = -30, asked = -30, gps = -30))
    assertEquals("pochi minuti avanti sono tolleranza", Answer.REUSE, decide(fix = -3))
  }

  @Test fun `chi gira da solo chiede alla rete, e il GPS e' una seconda scelta`() {
    val all = setOf(LocationPlan.FUSED, LocationPlan.NETWORK, LocationPlan.GPS)
    fun stages(enabled: Set<String>, fine: Boolean = true, gps: Boolean) = LocationPlan.routineStages(enabled, fine, gps).map { it.providers }
    assertEquals(listOf(listOf(LocationPlan.NETWORK)), stages(all, gps = false))
    assertEquals(listOf(listOf(LocationPlan.NETWORK), listOf(LocationPlan.FUSED, LocationPlan.GPS)), stages(all, gps = true))
    // Senza provider di rete anche «fused» accende il GPS: vale lo stesso tetto.
    assertEquals(emptyList<List<String>>(), stages(all - LocationPlan.NETWORK, gps = false))
    assertEquals(listOf(listOf(LocationPlan.NETWORK), listOf(LocationPlan.FUSED)), stages(all, fine = false, gps = true))
  }
}
