package dev.pampa.fluidweather.core.ui

/** La matematica del collasso della testata: quanto e' scorsa. Pura: si verifica sul computer con tre numeri. */
object HeaderCollapse {

  /** Finche' la testata non e' stata misurata: circa la sua altezza a densita' media. */
  const val DEFAULT_TRAVEL_PX: Float = 420f

  /** 0 = testata grande a riposo, 1 = del tutto scorsa via. */
  fun progress(scrolledPx: Float, travelPx: Float): Float {
    if (!travelPx.isFinite() || travelPx <= 1f) return if (scrolledPx > 0f) 1f else 0f
    return (scrolledPx / travelPx).coerceIn(0f, 1f)
  }
}
