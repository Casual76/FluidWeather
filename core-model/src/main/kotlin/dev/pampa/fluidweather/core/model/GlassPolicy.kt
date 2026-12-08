package dev.pampa.fluidweather.core.model

/** Il livello del vetro (e della scena): pieno, ridotto, o superfici opache dichiarate. */
enum class GlassLevel { FULL, REDUCED, OFF }

/** Stile grafico del widget sulla schermata Home (D-06). */
enum class WidgetStyle {
  /** Cielo dipinto del momento (default). */
  SKY,
  /** Superficie e palette del tema dell'app (`engineWidgetPalette`). */
  APP_THEME,
}

/**
 * Le scelte dell'utente sull'aspetto adattivo, come da onboarding (fase 15): livello manuale,
 * "decidi tu" e "riduci in risparmio energia". Prima dell'onboarding: auto, con prudenza.
 */
data class AppearanceSettings(
  val autoGlass: Boolean = true,
  val manualLevel: GlassLevel = GlassLevel.FULL,
  val reduceOnPowerSave: Boolean = true,
  /** Riflessi del vetro 4.0 guidati dall'inclinazione del dispositivo (`LocalFluidGlassMotionLight`). */
  val glassMotionLight: Boolean = false,
  /** Stile del widget Home: cielo dipinto di serie oppure tema dell'app. */
  val widgetStyle: WidgetStyle = WidgetStyle.SKY,
)

/**
 * La politica del vetro adattivo, pura: (scelte, risparmio energia, tier del dispositivo) ->
 * livello effettivo. Il tier lo misura chi ha un Context; la decisione vive qui, coi test.
 */
object GlassPolicy {

  fun resolve(
    settings: AppearanceSettings,
    powerSaveActive: Boolean,
    deviceTier: GlassLevel,
  ): GlassLevel {
    val chosen = if (settings.autoGlass) deviceTier else settings.manualLevel
    return if (powerSaveActive && settings.reduceOnPowerSave) chosen.stepDown() else chosen
  }

  private fun GlassLevel.stepDown(): GlassLevel = when (this) {
    GlassLevel.FULL -> GlassLevel.REDUCED
    GlassLevel.REDUCED -> GlassLevel.OFF
    GlassLevel.OFF -> GlassLevel.OFF
  }
}
