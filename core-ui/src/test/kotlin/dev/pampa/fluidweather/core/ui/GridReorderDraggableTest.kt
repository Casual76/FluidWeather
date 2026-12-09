package dev.pampa.fluidweather.core.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Ondata 2c-4a · Solo le tessere si trascinano. Testata, allerte, routine e le schede del Laboratorio stanno nella stessa
 * griglia, ma un tocco lungo su di loro non deve partire come riordino (che fermerebbe lo scorrimento e riscriverebbe
 * l'ordine salvato).
 */
class GridReorderDraggableTest {

  private fun cell(key: String, top: Float) = GridReorder.CellBounds(key, 0f, top, 100f, 100f)

  @Test
  fun `le schede del Laboratorio e le righe fisse non sono celle da trascinare`() {
    val cells = listOf(
      cell("header", 0f),
      cell("routines", 100f),
      cell("nowcast", 200f),
      cell("hourly", 300f),
      cell("lab_header", 400f),
      cell("lab-activities", 500f),
      cell("lab-diary", 600f),
    )
    val tiles = setOf("nowcast", "hourly", "daily")
    val draggable = GridReorder.draggableCells(cells, tiles)
    assertEquals(listOf("nowcast", "hourly"), draggable.map { it.key })

    // Un tocco lungo sulla scheda del Laboratorio non trova nessuna cella; trascinando una tessera sopra di lei, nessun bersaglio.
    assertNull(draggable.firstOrNull { it.contains(50f, 550f) })
    assertNull(GridReorder.targetKey(draggable, "hourly", 50f, 550f))
    assertEquals("nowcast", GridReorder.targetKey(draggable, "hourly", 50f, 250f))
  }
}
