package dev.pampa.fluidweather.feature.settings

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.foundation.AccentMode
import dev.antigravity.fluidengine.foundation.EngineAppearanceItem
import dev.antigravity.fluidengine.foundation.EngineHapticsStrength
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.FluidDeviceConditions
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.storage.EngineSettingsStore
import dev.antigravity.fluidengine.ui.fluid.FluidAppearance
import dev.antigravity.fluidengine.ui.fluid.FluidAppearanceStrings
import dev.antigravity.fluidengine.ui.fluid.FluidChoiceRow
import dev.antigravity.fluidengine.ui.fluid.FluidColorDot
import dev.antigravity.fluidengine.ui.fluid.FluidGlassPreference
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSliderRow
import dev.antigravity.fluidengine.ui.fluid.FluidToggleRow
import dev.antigravity.fluidengine.ui.fluid.GlassDefaults
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.haptics.FluidHapticEvent
import dev.antigravity.fluidengine.ui.haptics.rememberFluidHaptics
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.fluidweather.core.data.AppearanceSettingsStore
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.ui.LocalPampaAccountOpen
import dev.pampa.fluidweather.core.ui.LocalTutorialController
import dev.pampa.fluidweather.core.ui.SceneBudgetPolicy
import dev.pampa.fluidweather.core.ui.SceneThrottleReason
import dev.pampa.fluidweather.core.ui.WeatherAccent
import dev.pampa.fluidweather.core.ui.deviceGlassTier
import dev.pampa.fluidweather.core.ui.isPowerSaveActive
import dev.pampa.fluidweather.strings.R
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Tutto quello che la categoria "Aspetto" tocca. */
class AppearanceDependencies(
  val engineSettings: EngineSettingsStore,
  val appearanceStore: AppearanceSettingsStore,
)

/**
 * Aspetto (fase 15, allineata a Fluid Engine 4.0 R35): colore (accento dal meteo, Material You su
 * Android 12+, palette con `FluidColorDot`), tema con `FluidAppearance` e `updateFromApp` (pronto
 * per l'aspetto condiviso di Pampa Store), cursore di trasparenza del vetro 4.0, luce in movimento,
 * livello adattivo del vetro, aptica con intensita' (`EngineHapticsStrength`) e suggerimenti.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppearanceScreen(deps: AppearanceDependencies, onBack: () -> Unit) {
  val scope = rememberCoroutineScope()
  val haptics = rememberFluidHaptics()
  val resources = LocalResources.current
  val configuration = LocalConfiguration.current
  val engineWords = remember(resources, configuration) { FluidAppearanceStrings.fromResources(resources) }
  val engine by deps.engineSettings.settings.collectAsState(initial = EngineSettings())
  val storeOrigin by deps.engineSettings.appearanceOrigin.collectAsState(initial = null)
  // Ad Account Pampa chiuso non si nomina neanche l'aspetto preso dallo Store: il tema continua a seguirlo, qui non si dice.
  val sharedOrigin = storeOrigin.takeIf { LocalPampaAccountOpen.current }
  val appearance by deps.appearanceStore.settings.collectAsState(initial = AppearanceSettings())
  val dynamicSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
  val isDark = GlassDefaults.isDarkSurface()
  HapticsPreviewEffect(engine.hapticsEnabled)

  var glassDraft by remember { mutableStateOf<Float?>(null) }
  var glassGen by remember { mutableIntStateOf(0) }
  val latestGlassWrite = remember { AtomicReference<Float?>(null) }
  var strengthDraft by remember { mutableStateOf<Float?>(null) }
  var strengthGen by remember { mutableIntStateOf(0) }
  val latestStrengthWrite = remember { AtomicReference<Float?>(null) }

  // Usa l'overload a lambda di `updateFromApp` dentro `NonCancellable`: trasforma lo stato piu'
  // recente dentro DataStore senza mai perdere l'ultima modifica se l'utente esce o ruota.
  fun updateEngine(transform: (EngineSettings) -> EngineSettings) {
    scope.launch {
      withContext(NonCancellable) { deps.engineSettings.updateFromApp(transform) }
    }
  }

  val activeAccentMode = if (engine.accentMode == AccentMode.DYNAMIC && (!dynamicSupported || !engine.dynamicColorEnabled)) {
    AccentMode.BRAND
  } else {
    engine.accentMode
  }
  val accentOrigin = FluidAppearance.originLabel(EngineAppearanceItem.Accent, sharedOrigin, engineWords)
  val themeChoice = FluidAppearance.themeChoice(engine)
  val themeOrigin = FluidAppearance.originLabel(EngineAppearanceItem.Theme, sharedOrigin, engineWords)
  val glassOrigin = FluidAppearance.originLabel(EngineAppearanceItem.Glass, sharedOrigin, engineWords)
  val effectiveGlassPref = FluidGlassPreference.effective(glassDraft ?: engine.glassPreference ?: FluidGlassPreference.Default)

  FluidScreen(title = stringResource(R.string.appear_title), onBack = onBack) {
    item { FluidSectionHeader(title = stringResource(R.string.appear_color)) }
    item {
      FluidListGroup(modifier = Modifier.selectableGroup()) {
        FluidChoiceRow(
          title = stringResource(R.string.appear_from_weather),
          subtitle = FluidAppearance.withOrigin(
            stringResource(R.string.appear_from_weather_desc),
            accentOrigin.takeIf { activeAccentMode == AccentMode.BRAND },
          ),
          selected = activeAccentMode == AccentMode.BRAND,
          onSelect = { updateEngine { it.copy(accentMode = AccentMode.BRAND) } },
        )
        if (dynamicSupported) {
          FluidListDivider()
          FluidChoiceRow(
            title = "Material You",
            subtitle = FluidAppearance.withOrigin(
              stringResource(R.string.appear_material_you_desc),
              accentOrigin.takeIf { activeAccentMode == AccentMode.DYNAMIC },
            ),
            selected = activeAccentMode == AccentMode.DYNAMIC,
            onSelect = {
              updateEngine { it.copy(accentMode = AccentMode.DYNAMIC, dynamicColorEnabled = true) }
            },
          )
        }
        FluidListDivider()
        FluidChoiceRow(
          title = stringResource(R.string.appear_palette),
          subtitle = FluidAppearance.withOrigin(
            stringResource(R.string.appear_palette_desc),
            accentOrigin.takeIf { activeAccentMode == AccentMode.CUSTOM_PRESET },
          ),
          selected = activeAccentMode == AccentMode.CUSTOM_PRESET,
          onSelect = { updateEngine { it.copy(accentMode = AccentMode.CUSTOM_PRESET) } },
        )
        AnimatedVisibility(
          visible = activeAccentMode == AccentMode.CUSTOM_PRESET,
          enter = if (LocalFluidMotionPolicy.current.reducedMotion) EnterTransition.None else fadeIn() + expandVertically(),
          exit = if (LocalFluidMotionPolicy.current.reducedMotion) ExitTransition.None else fadeOut() + shrinkVertically(),
        ) {
          Column {
            FluidListDivider()
            FlowRow(
              horizontalArrangement = Arrangement.spacedBy(4.dp),
              verticalArrangement = Arrangement.spacedBy(4.dp),
              modifier = Modifier
                .selectableGroup()
                .padding(start = 7.dp, end = 16.dp, top = 6.dp, bottom = 8.dp),
            ) {
              WeatherAccent.palettes.forEach { preset ->
                val label = when (preset.name) {
                  WeatherAccent.Amethyst.name -> stringResource(R.string.accent_amethyst)
                  WeatherAccent.Indigo.name -> stringResource(R.string.accent_indigo)
                  else -> preset.label
                }
                FluidColorDot(
                  color = preset.resolve(isDark),
                  selected = engine.customAccentName.equals(preset.name, ignoreCase = true),
                  onClick = {
                    updateEngine {
                      it.copy(
                        accentMode = AccentMode.CUSTOM_PRESET,
                        customAccentName = preset.name,
                      )
                    }
                  },
                  label = label,
                )
              }
            }
          }
        }
      }
    }

    item { FluidSectionHeader(title = stringResource(R.string.appear_theme)) }
    item {
      FluidListGroup(modifier = Modifier.selectableGroup()) {
        listOf(
          ThemeMode.SYSTEM to stringResource(R.string.appear_theme_system),
          ThemeMode.LIGHT to stringResource(R.string.appear_theme_light),
          ThemeMode.DARK to stringResource(R.string.appear_theme_dark),
        ).forEachIndexed { index, (mode, label) ->
          if (index > 0) FluidListDivider()
          FluidChoiceRow(
            title = label,
            subtitle = FluidAppearance.withOrigin(
              if (mode == ThemeMode.SYSTEM) stringResource(R.string.appear_theme_system_desc) else "",
              themeOrigin.takeIf { mode == themeChoice },
            ),
            selected = mode == themeChoice,
            onSelect = { updateEngine { FluidAppearance.withThemeMode(it, mode) } },
          )
        }
        FluidListDivider()
        FluidToggleRow(
          title = stringResource(R.string.appear_pure_black),
          subtitle = stringResource(R.string.appear_pure_black_desc),
          checked = FluidAppearance.isPureBlack(engine),
          onCheckedChange = { on -> updateEngine { FluidAppearance.withPureBlack(it, on) } },
          enabled = themeChoice != ThemeMode.LIGHT,
        )
      }
    }
    item {
      FluidSectionFootnote(text = stringResource(R.string.appear_home_note))
    }

    item { FluidSectionHeader(title = stringResource(R.string.appear_glass)) }
    item {
      FluidListGroup {
        FluidSliderRow(
          title = engineWords.glassPreference,
          subtitle = FluidAppearance.withOrigin(engineWords.glassPreferenceDetail, glassOrigin),
          value = effectiveGlassPref,
          onValueChange = { value ->
            val clamped = FluidGlassPreference.effective(value)
            glassDraft = clamped
            latestGlassWrite.set(clamped)
            val gen = ++glassGen
            scope.launch {
              withContext(NonCancellable) {
                val toWrite = latestGlassWrite.getAndSet(null) ?: return@withContext
                deps.engineSettings.updateFromApp { it.copy(glassPreference = toWrite) }
              }
              if (glassGen == gen) glassDraft = null
            }
          },
          valueLabel = FluidAppearance.glassPreferenceLabel(effectiveGlassPref, engineWords),
          valueRange = FluidGlassPreference.Transparent..FluidGlassPreference.Default,
          snapValues = listOf(FluidGlassPreference.Default),
        )
        FluidListDivider()
        FluidToggleRow(
          title = engineWords.glassMotionLight,
          subtitle = engineWords.glassMotionLightDetail,
          checked = appearance.glassMotionLight,
          onCheckedChange = { scope.launch { deps.appearanceStore.setGlassMotionLight(it) } },
        )
      }
    }
    item {
      FluidListGroup(modifier = Modifier.selectableGroup()) {
        FluidToggleRow(
          title = stringResource(R.string.appear_glass_auto),
          subtitle = stringResource(R.string.appear_glass_auto_desc),
          checked = appearance.autoGlass,
          onCheckedChange = { scope.launch { deps.appearanceStore.setAutoGlass(it) } },
        )
        GlassLevel.entries.forEach { level ->
          FluidListDivider()
          FluidChoiceRow(
            title = level.label(),
            subtitle = level.description(),
            selected = !appearance.autoGlass && appearance.manualLevel == level,
            onSelect = { scope.launch { deps.appearanceStore.setManualLevel(level) } },
          )
        }
        FluidListDivider()
        FluidToggleRow(
          title = stringResource(R.string.appear_glass_power_save),
          subtitle = stringResource(R.string.appear_glass_power_save_desc),
          checked = appearance.reduceOnPowerSave,
          onCheckedChange = { scope.launch { deps.appearanceStore.setReduceOnPowerSave(it) } },
        )
      }
    }
    item {
      val context = LocalContext.current
      val conditions by FluidDeviceConditions.state.collectAsState()
      val decorativeMotion = LocalFluidMotionPolicy.current.allowDecorativeMotion
      val deviceTier = remember(context) { deviceGlassTier(context) }
      val budget = remember(appearance, deviceTier, conditions, decorativeMotion) {
        SceneBudgetPolicy.resolve(
          appearance = appearance,
          deviceTier = deviceTier,
          conditions = conditions,
          decorativeMotionAllowed = decorativeMotion,
          fallbackPowerSave = isPowerSaveActive(context),
        )
      }
      val reasonRes = when (budget.reason) {
        SceneThrottleReason.POWER_SAVE -> R.string.appear_scene_budget_power_save
        SceneThrottleReason.THERMAL_FAIR -> R.string.appear_scene_budget_thermal_fair
        SceneThrottleReason.THERMAL_SERIOUS -> R.string.appear_scene_budget_thermal_serious
        SceneThrottleReason.THERMAL_CRITICAL -> R.string.appear_scene_budget_thermal_critical
        SceneThrottleReason.REDUCED_MOTION -> R.string.appear_scene_budget_reduced_motion
        SceneThrottleReason.NONE, SceneThrottleReason.GLASS_OFF -> null
      }
      if (reasonRes != null) {
        FluidSectionFootnote(text = stringResource(reasonRes))
      }
    }

    item { FluidSectionHeader(title = stringResource(R.string.appear_touch)) }
    item {
      FluidListGroup {
        FluidToggleRow(
          title = stringResource(R.string.appear_haptics),
          subtitle = stringResource(R.string.appear_haptics_desc),
          checked = engine.hapticsEnabled,
          onCheckedChange = { on -> updateEngine { it.copy(hapticsEnabled = on) } },
        )
        FluidListDivider()
        val strength = EngineHapticsStrength.coerce(strengthDraft ?: engine.hapticsStrength)
        FluidSliderRow(
          title = stringResource(R.string.appear_haptics_strength),
          subtitle = stringResource(R.string.appear_haptics_strength_desc),
          value = strength,
          onValueChange = { value ->
            val coerced = EngineHapticsStrength.coerce(value)
            strengthDraft = coerced
            latestStrengthWrite.set(coerced)
            val gen = ++strengthGen
            scope.launch {
              withContext(NonCancellable) {
                val toWrite = latestStrengthWrite.getAndSet(null) ?: return@withContext
                deps.engineSettings.updateFromApp { it.copy(hapticsStrength = toWrite) }
              }
              if (strengthGen == gen) strengthDraft = null
            }
          },
          onValueChangeFinished = {
            if (engine.hapticsEnabled) haptics.play(FluidHapticEvent.Tap)
          },
          valueLabel = "${(strength * 100f).roundToInt()}%",
          valueRange = EngineHapticsStrength.Range,
          snapValues = listOf(EngineHapticsStrength.Default),
          enabled = engine.hapticsEnabled,
        )
        val tutorials = LocalTutorialController.current
        if (tutorials != null) {
          val tutorialsOff by tutorials.disabled.collectAsState()
          FluidListDivider()
          FluidToggleRow(
            title = stringResource(R.string.appear_tutorials),
            subtitle = stringResource(R.string.appear_tutorials_desc),
            checked = !tutorialsOff,
            onCheckedChange = { on -> tutorials.setDisabled(!on) },
          )
        }
      }
    }

    if (FluidAppearance.showsFollowShared(sharedOrigin, hasCallback = true)) {
      item {
        FluidListGroup {
          FluidListRow(
            title = engineWords.followShared,
            subtitle = engineWords.followSharedDetail,
            onClick = { scope.launch { deps.engineSettings.followShared() } },
            disclosure = false,
          )
        }
      }
    }
  }
}

/**
 * Accendendo l'aptica lo switch resta muto: ha gia' vibrato (per niente) prima che
 * l'impostazione arrivasse fin qui. Il primo feedback lo diamo appena l'interruttore e' vero,
 * cosi' chi lo accende sente subito com'e' fatto.
 */
@Composable
private fun HapticsPreviewEffect(enabled: Boolean) {
  val haptics = rememberFluidHaptics()
  var previous by remember { mutableStateOf<Boolean?>(null) }
  LaunchedEffect(enabled) {
    val was = previous
    previous = enabled
    if (was == false && enabled) haptics.play(FluidHapticEvent.ToggleOn)
  }
}
