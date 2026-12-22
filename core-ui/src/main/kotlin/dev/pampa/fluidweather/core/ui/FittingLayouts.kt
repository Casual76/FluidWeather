package dev.pampa.fluidweather.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.MultiContentMeasurePolicy
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Disposizioni per un telefono stretto o col testo grande. Quando una parola non ci sta non si taglia e non si spezza: si
 * tolgono colonne, o il valore scende sotto il suo nome. Chi deve restare su una riga sola lo dice con
 * `Modifier.width(IntrinsicSize.Max)`, e qui conta per intero.
 */

/**
 * Una griglia a colonne uguali, al piu' [most], che ne toglie finche' la parola piu' lunga di ogni casella sta intera. Le
 * caselle della stessa riga sono alte uguali.
 */
@Composable
fun WordGrid(most: Int, modifier: Modifier = Modifier, gap: Dp = 10.dp, rowGap: Dp = gap, content: @Composable () -> Unit) {
  Layout(content, modifier, remember(most, gap, rowGap) { WordGridPolicy(most, gap, rowGap) })
}

private class WordGridPolicy(val most: Int, val gap: Dp, val rowGap: Dp) : MeasurePolicy {
  override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
    val between = gap.roundToPx()
    val width = constraints.widthOr { maxIntrinsicWidth(measurables, Constraints.Infinity) }
    fun cell(columns: Int) = (width - between * (columns - 1)) / columns
    val widest = measurables.longestWord()
    val columns = (most downTo 2).firstOrNull { cell(it) >= widest } ?: 1
    val each = cell(columns).coerceAtLeast(0)
    val rows = measurables.chunked(columns).map { row ->
      val height = row.maxOf { it.minIntrinsicHeight(each) }
      row.map { it.measure(Constraints(minWidth = each, maxWidth = each, minHeight = height)) }
    }
    val below = rowGap.roundToPx()
    val heights = rows.map { row -> row.maxOf { it.height } }
    return layout(width, heights.sum() + below * (rows.size - 1).coerceAtLeast(0)) {
      var y = 0
      rows.forEachIndexed { i, row ->
        row.forEachIndexed { column, cell -> cell.placeRelative(column * (each + between), y) }
        y += heights[i] + below
      }
    }
  }

  override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int = measurables.longestWord()

  override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<IntrinsicMeasurable>, height: Int): Int =
    measurables.widest() * most + gap.roundToPx() * (most - 1)
}

/**
 * [start] a sinistra ed [end] in fondo alla riga; se cosi' una parola di [start] si spezzerebbe, [end] va sotto, dallo stesso
 * margine. [besideFrom]: sotto questa larghezza [end] sta sempre sotto, cosi' le caselle di una griglia si somigliano.
 */
@Composable
fun SideOrBelow(
  start: @Composable () -> Unit,
  end: @Composable () -> Unit,
  modifier: Modifier = Modifier,
  gap: Dp = 12.dp,
  belowGap: Dp = 2.dp,
  besideFrom: Dp = 0.dp,
) {
  Layout(listOf(start, end), modifier, remember(gap, belowGap, besideFrom) { SideOrBelowPolicy(gap, belowGap, besideFrom) })
}

private class SideOrBelowPolicy(override val gap: Dp, val belowGap: Dp, val besideFrom: Dp) : PairPolicy {
  override fun MeasureScope.measure(measurables: List<List<Measurable>>, constraints: Constraints): MeasureResult {
    val (starts, ends) = measurables
    val width = constraints.widthOr { maxIntrinsicWidth(measurables, Constraints.Infinity) }
    val endWidth = ends.widest()
    val room = width - if (endWidth > 0) endWidth + gap.roundToPx() else 0
    val beside = width >= besideFrom.roundToPx() && starts.longestWord() <= room
    val left = starts.map { it.measure(Constraints(maxWidth = if (beside) room else width)) }
    val right = ends.map { it.measure(Constraints(maxWidth = if (beside) endWidth else width)) }
    val leftHeight = left.maxOfOrNull { it.height } ?: 0
    val rightHeight = right.maxOfOrNull { it.height } ?: 0
    val content = if (beside) maxOf(leftHeight, rightHeight) else leftHeight + belowGap.roundToPx() + rightHeight
    val height = maxOf(content, constraints.minHeight)
    return layout(width, height) {
      left.forEach { it.placeRelative(0, if (beside) (height - it.height) / 2 else 0) }
      right.forEach {
        if (beside) it.placeRelative(width - it.width, (height - it.height) / 2) else it.placeRelative(0, content - it.height)
      }
    }
  }
}

/**
 * [leading] (un'icona, un quadrante) e accanto il testo di [content]; se cosi' la sua parola piu' lunga si spezzerebbe, il
 * testo va sotto, a tutta larghezza.
 */
@Composable
fun BesideOrUnder(leading: @Composable () -> Unit, modifier: Modifier = Modifier, gap: Dp = 12.dp, content: @Composable () -> Unit) {
  Layout(listOf(leading, content), modifier, remember(gap) { BesideOrUnderPolicy(gap) })
}

private class BesideOrUnderPolicy(override val gap: Dp) : PairPolicy {
  override fun MeasureScope.measure(measurables: List<List<Measurable>>, constraints: Constraints): MeasureResult {
    val width = constraints.widthOr { maxIntrinsicWidth(measurables, Constraints.Infinity) }
    val lead = measurables[0].single().measure(Constraints(maxWidth = width))
    val text = measurables[1].single()
    val space = gap.roundToPx()
    val room = width - lead.width - space
    val beside = measurables[1].longestWord() <= room
    val placed = text.measure(Constraints(maxWidth = if (beside) room else width))
    val height = if (beside) maxOf(lead.height, placed.height) else lead.height + space / 2 + placed.height
    return layout(width, height) {
      lead.placeRelative(0, if (beside) (height - lead.height) / 2 else 0)
      if (beside) placed.placeRelative(lead.width + space, (height - placed.height) / 2) else placed.placeRelative(0, height - placed.height)
    }
  }
}

/** Due parti, accanto o una sotto l'altra: quanto e' larga la parola piu' lunga, e quanto serve per stare accanto. */
private interface PairPolicy : MultiContentMeasurePolicy {
  val gap: Dp

  override fun IntrinsicMeasureScope.minIntrinsicWidth(measurables: List<List<IntrinsicMeasurable>>, height: Int): Int =
    measurables.flatten().longestWord()

  override fun IntrinsicMeasureScope.maxIntrinsicWidth(measurables: List<List<IntrinsicMeasurable>>, height: Int): Int =
    measurables.sumOf { it.widest() } + gap.roundToPx()
}

/** La larghezza offerta; quando chi chiede solo «quanto saresti alto» non ne offre una, quella naturale. */
private inline fun Constraints.widthOr(natural: () -> Int): Int = if (hasBoundedWidth) maxWidth else natural()

private fun List<IntrinsicMeasurable>.longestWord(): Int = maxOfOrNull { it.minIntrinsicWidth(Constraints.Infinity) } ?: 0

private fun List<IntrinsicMeasurable>.widest(): Int = maxOfOrNull { it.maxIntrinsicWidth(Constraints.Infinity) } ?: 0
