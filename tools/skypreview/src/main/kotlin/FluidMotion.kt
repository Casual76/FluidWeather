package dev.antigravity.fluidengine.ui.fluid

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween

/** Quel poco del movimento dell'engine che i sorgenti del cielo nominano: qui i fotogrammi sono fermi, e non si muove niente. */
object FluidMotion {
  fun <T> color(durationMillis: Int): AnimationSpec<T> = tween(durationMillis, easing = FastOutSlowInEasing)
}
