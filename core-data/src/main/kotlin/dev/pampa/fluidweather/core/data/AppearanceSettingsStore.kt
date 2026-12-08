package dev.pampa.fluidweather.core.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.pampa.fluidweather.core.model.AppearanceSettings
import dev.pampa.fluidweather.core.model.GlassLevel
import dev.pampa.fluidweather.core.model.WidgetStyle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.appearanceStore: DataStore<Preferences> by preferencesDataStore(
  name = "appearance",
  // Corrotto = si riparte da vuoto. Senza, ogni lettura E ogni scrittura falliscono per
  // sempre, in silenzio (i chiamanti hanno tutti un runCatching), e l'unico rimedio resta
  // cancellare i dati dell'app.
  corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** La persistenza delle scelte d'aspetto; il modello e la politica vivono in core-model. */
class AppearanceSettingsStore(private val context: Context) {

  val settings: Flow<AppearanceSettings> = context.appearanceStore.data.map(::decodeSettings)

  suspend fun current(): AppearanceSettings = settings.first()

  suspend fun setAutoGlass(enabled: Boolean) {
    context.appearanceStore.edit { it[Keys.AutoGlass] = enabled }
  }

  suspend fun setManualLevel(level: GlassLevel) {
    context.appearanceStore.edit { it[Keys.ManualLevel] = level.name }
  }

  suspend fun setReduceOnPowerSave(enabled: Boolean) {
    context.appearanceStore.edit { it[Keys.ReduceOnPowerSave] = enabled }
  }

  suspend fun setGlassMotionLight(enabled: Boolean) {
    context.appearanceStore.edit { it[Keys.GlassMotionLight] = enabled }
  }

  suspend fun setWidgetStyle(style: WidgetStyle) {
    context.appearanceStore.edit { it[Keys.WidgetStyle] = style.name }
  }

  /** Scrive tutte le preferenze d'aspetto in una sola transazione (ripristino backup). */
  suspend fun replace(settings: AppearanceSettings) {
    context.appearanceStore.edit {
      it[Keys.AutoGlass] = settings.autoGlass
      it[Keys.ManualLevel] = settings.manualLevel.name
      it[Keys.ReduceOnPowerSave] = settings.reduceOnPowerSave
      it[Keys.GlassMotionLight] = settings.glassMotionLight
      it[Keys.WidgetStyle] = settings.widgetStyle.name
    }
  }

  /** Rollback CAS atomico per-campo in una sola transazione `DataStore.edit`. */
  suspend fun rollback(expected: AppearanceSettings, previous: AppearanceSettings) {
    context.appearanceStore.edit { prefs ->
      val current = decodeSettings(prefs)
      if (current.autoGlass == expected.autoGlass) prefs[Keys.AutoGlass] = previous.autoGlass
      if (current.manualLevel == expected.manualLevel) prefs[Keys.ManualLevel] = previous.manualLevel.name
      if (current.reduceOnPowerSave == expected.reduceOnPowerSave) {
        prefs[Keys.ReduceOnPowerSave] = previous.reduceOnPowerSave
      }
      if (current.glassMotionLight == expected.glassMotionLight) {
        prefs[Keys.GlassMotionLight] = previous.glassMotionLight
      }
      if (current.widgetStyle == expected.widgetStyle) prefs[Keys.WidgetStyle] = previous.widgetStyle.name
    }
  }

  private fun decodeSettings(preferences: Preferences): AppearanceSettings = AppearanceSettings(
    autoGlass = preferences[Keys.AutoGlass] ?: true,
    manualLevel = preferences[Keys.ManualLevel]?.let { name ->
      runCatching { GlassLevel.valueOf(name) }.getOrNull()
    } ?: GlassLevel.FULL,
    reduceOnPowerSave = preferences[Keys.ReduceOnPowerSave] ?: true,
    glassMotionLight = preferences[Keys.GlassMotionLight] ?: false,
    widgetStyle = preferences[Keys.WidgetStyle]?.let { name ->
      runCatching { WidgetStyle.valueOf(name) }.getOrNull()
    } ?: WidgetStyle.SKY,
  )

  private object Keys {
    val AutoGlass = booleanPreferencesKey("glass_auto")
    val ManualLevel = stringPreferencesKey("glass_manual_level")
    val ReduceOnPowerSave = booleanPreferencesKey("glass_reduce_on_power_save")
    val GlassMotionLight = booleanPreferencesKey("glass_motion_light")
    val WidgetStyle = stringPreferencesKey("widget_style")
  }
}

/**
 * L'ordine della griglia della home, per id di widget. Una stringa CSV e non una tabella:
 * e' UNA preferenza, non un dataset — e un id sconosciuto (widget rimosso in un refactor)
 * si scarta in lettura senza migrazioni.
 */
class HomeLayoutStore(private val context: Context) {

  val order: Flow<List<String>> = context.appearanceStore.data.map { preferences ->
    preferences[Keys.Order]?.split(',')?.filter { it.isNotBlank() } ?: emptyList()
  }

  suspend fun current(): List<String> = order.first()

  suspend fun setOrder(ids: List<String>) {
    context.appearanceStore.edit { it[Keys.Order] = ids.joinToString(",") }
  }

  /** Rollback CAS atomico dell'ordine griglia in una sola transazione `DataStore.edit`. */
  suspend fun rollback(expected: List<String>, previous: List<String>) {
    context.appearanceStore.edit { prefs ->
      val current = prefs[Keys.Order]?.split(',')?.filter { it.isNotBlank() } ?: emptyList()
      if (current == expected) {
        prefs[Keys.Order] = previous.joinToString(",")
      }
    }
  }

  private object Keys {
    val Order = stringPreferencesKey("home_widget_order")
  }
}
