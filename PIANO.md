# Piano di Migrazione e Rinnovamento — FluidWeather su Fluid Engine 4.0 (R35)

**Stato:** Piano approvato da Alessio (2026-12-07) — **Esecuzione avviata (Fase 0 in corso)**  
**Branch:** `t3/fluid-engine-r35-migration` (da `main` / stable `2.1.3`, `versionCode 24`)  
**Target Engine:** Fluid Engine `4.0.0-dev` — R35, commit [`5616b73c29e1872aaee6a30436ce9ab4d1bf52db`](https://github.com/Casual76/fluid-engine/commit/5616b73c29e1872aaee6a30436ce9ab4d1bf52db) (`origin/t3/liquid-glass-engine`) — con richieste `FW-01` e `FW-02` inviate per **R36** sul thread `[Fluid engine v4](t3-thread://v2/0c1f503b-15df-4bc4-b7b1-2a6da10718fe/de03f6aa-4554-40f4-8fd1-abdcf2ed6bd5)`  
**Licenza:** GPL-3.0 (confermata; zero dipendenze proprietarie Google Play Services)

---

## 1. Sintesi dell'Audit Tecnico (Stato Attuale 2.1.3)

FluidWeather parte da una base architettonica molto sana e modulare (**18 moduli App/Core/Feature**, ~20.890 righe Kotlin UI/Feature + core meteo/nowcast/AI/testbench, **1.358 unit test JVM** in 197 file, **90 test strumentati** in 25 file, **35 test Python**).

### Punti di forza già conformi
- **Zero** `RoundedCornerShape`, **zero** `tween(`/`spring(` scritti a mano, **zero** `LocalHapticFeedback`, **zero** icone `Icons.Outlined`/`Filled`.
- Già migrata a `FluidNavHost`, `FluidNotificationHost`, `FluidMorphMenuHost`, `FluidGlassModalHost`, `FluidTutorialHost`, `EngineHttp` (100% HTTP su `engine-net`, zero OkHttp diretto), `LocationManager` nativo (zero Play Services), MapLibre `android-sdk-opengl:13.7.1` in `TextureView` + OpenFreeMap.
- Room v8 con migrazioni conservative testate (`6→7→8`), `DataWipeGuard` generazionale, 1.633 stringhe bilingui IT/EN in parità esatta (`core-strings`).
- `RECORD_AUDIO` già dichiarato in `core-ai/src/main/AndroidManifest.xml` (già conforme al breaking change `M-14` di Engine 4.0).
- `WeatherToolHostProvider` già conforme alla rimozione del permesso `AI_TOOLS` (controllo firma) con 35 tool meteo in 10 gruppi.

### Blocchi immediati e rischi scoperti dall'audit (3.0.5 → 4.0 R35)
1. **Blocco configurazione Gradle (`engine-vault` mancante):** in 4.0 `engine-ai` dipende da `:engine-vault` (per `FluidKeystoreKey`). `settings.gradle` e `engine.properties` vanno aggiornati subito aggiungendo `engine-vault` (retrocompatibilità totale delle chiavi AI esistenti: stesso alias `fluidweather.ai` e formato `v1:`).
2. **Compile break `HapticsLabScreen.kt`:** `FluidHapticEvent` in 4.0 aggiunge `KeyTap` e `KeyRepeat` (32 eventi vs 30); i `when` esaustivi in `feature-settings/.../HapticsLabScreen.kt` e `HapticsTest` vanno aggiornati.
3. **Regressione sicurezza/grounding in `ChatGrounding.kt` (CRITICO):** in 4.0 (`F9.10e`) `AiOrchestratorConfig.longHistory` è `true` di default e salva i `Message.ToolResult` grezzi in `Exchange.messages`. `commitGroundedHistory()` in `core-ai/.../grounding/ChatGrounding.kt` oggi non svuota `messages`/`fence`: va corretto subito (azzerando `messages = emptyList(), fence = null` e/o impostando `longHistory = false`) per non far trapelare dati grezzi/scaduti nei turni successivi.
4. **Rottura `AiUiStringsTest` e regressione silenziosa i18n `FluidLabels`:**
   - `FluidAssistantStrings` + `FluidAiSettingsStrings` passano da 214 a ~286 campi; in 4.0 sono bilingui nativi con `.of(fluidLanguage())`.
   - `core-ui/.../FluidWeatherLabels.kt` costruisce `FluidLabels(...)` passando solo i 15 campi della 3.0.5, sovrascrivendo i ~85 nuovi campi della 4.0 (`F8.119`) con i default italiani anche su telefoni in inglese.
5. **Bug latenti nei `FluidTheme` annidati (`HomeScreen`, `RadarScreen`, `OnboardingScreen`):** tutti e tre costruiscono un `EngineSettings(...)` nuovo da zero, ignorando `hapticsEnabled`, `hapticsStrength`, `amoledEnabled` e (in 4.0) `glassPreference` dell'utente. Inoltre in 4.0 `HomeScreen` deve governare `systemBars = !coveredByPage` per non sovrascrivere la barra di stato quando è coperta da `Settings`.
6. **Edge-to-edge e cold start (`MainActivity.kt` + `themes.xml`):** manca `window.isNavigationBarContrastEnforced = false` (regola obbligatoria 4.0 per navigazione a 3 tasti); `themes.xml` ha `windowLightStatusBar=true` su splash nero `0xFF0B0B0E`; il primo fotogramma può leggere `EngineSettingsStore.lastKnown()` (`F8.72`).
7. **Sicurezza chiavi meteo BYOK:** `ProviderKeysStore` (`core-data`) salva in chiaro le chiavi OpenWeatherMap/Meteosource in DataStore → va migrato su `engine-vault` (AES-256-GCM + StrongBox) con migrazione trasparente.
8. **Impatto prestazionale del passaggio automatico a `FluidGlassModel.Liquid` sulla Home:** `HomeScreen` ha 9 `GlassTile` (`sampleOnce = false`, `resampleIntervalMillis = 33L`) sopra `WeatherScene` a 30 Hz. Passando a `Liquid` (AGSL su API 33+), vanno verificate resa, contrasto (`WeatherGlassContrastTest`) e cadenza (ispirandosi a `F7.38`/`C8b` dell'engine: strato sfondo vivo per il vetro a cadenza controllata) su dispositivo reale.
9. **Altre segnalazioni emerse (fuori dalla sola migrazione engine, da confermare):**
   - `AppGraph.kt:260` istanzia ancora `NowcastEngine.trained(analogPolicy = AnalogPolicy.OFF)` (v2) invece di `NowcastEngine.v3()` pur essendo `ModelVersions.CURRENT_MODEL = v3-2026-10-01`.
   - `manifest.json` riporta una `beta: 2.2.0-beta.1` (17/11/2026) non presente su `main` (`2.1.3` dell'8/11/2026); le sue fix su broadcast `TIME_SET`/`TIMEZONE_CHANGED`/`MY_PACKAGE_REPLACED` e diagnostica canali rientrano naturalmente nella Fase 4 (`engine-notify`).
   - Zero test UI oggi su `RadarScreen`, `SettingsScreen`, `ReportSheet`, `BenchmarkSheet`, `LocationPane`, `HomeFloatingBar`, e zero test in `feature-report`.

---

## 2. Mappa di Adozione Ecosistema Pampa & Moduli Engine 4.0

| Modulo Engine 4.0 | Stato attuale | Proposta per FluidWeather | Note di contratto Engine 4.0 |
|---|---|---|---|
| `engine-foundation`, `engine-ui`, `engine-storage`, `engine-net`, `engine-config`, `engine-update` | Inclusi (3.0.5) | **Aggiornamento pieno a R35** (`Liquid`, Salto Estetico, `toolbar { }`, `FluidIcons` 500, `EngineNetwork`/`EngineConditions`) | Compatibili; `EngineSettingsStore` guadagna `updateFromApp`, `lastKnown()`, `glassPreference`, `hapticsStrength`. |
| `engine-vault` | Assente | **Obbligatorio (Fase 1)** — richiesto da `engine-ai` + migrazione `ProviderKeysStore` da chiaro a cifrato | Stesso formato chiavi AI `fluidweather.ai` (zero perdita dati). |
| `engine-widget` | Inclusi solo 2 simboli | **Rinnovamento completo (Fase 5)** — `previewLayout`/`previewImage` veri, `FluidWidgetShowcase` in-app con sfondo cielo e «Aggiungi alla Home», allineamento tema/accenti | Oggi `appwidget_initial.xml` è trasparente vuoto e `engineSettings` triggera ridisegni a vuoto. |
| `engine-notify` | Assente (6 canali custom in `core-cycle` + `core-sensor`) | **Adozione organica (Fase 4)** — 4 canali meteo preservando gli ID, Live Updates Android 16 per `CalibrationService` e `SurveillanceService`, pagina «Le notifiche non arrivano?» (vitale su Samsung), deep-link diretti | Mantenere `AlertPolicy` e `DailySummaryReceiver` (esegue ciclo + potatura Room), aggiungendo `TIME_SET`/`TIMEZONE_CHANGED`/`MY_PACKAGE_REPLACED`. |
| `engine-ai`, `engine-ai-ui`, `engine-ai-bridge` | Inclusi (BYOK + bridge v1) | **PampAI-first (Fase 6, D-01)** — rimozione BYOK LLM locale, migrazione chat in-app su **«Chiedi ad Aria»** (`AiAssistClient` + `AiAssistPage` + `FluidComposerPagePill` + `FluidAssistantReasoning` + `F9.11`), mantenimento riepilogo locale deterministico senza IA, e potenziamento ponte `WeatherToolHostProvider` a v2 (`DelegatingAiTool`, `describe`, **6 `ToolCard` canoniche** `weather/now`, `weather/hours`, `weather/day`, `weather/week`, `weather/alert`, `places/place`) | `dev.pampa.fluidweather` è già in `AiAssistPolicy.DEFAULT` (`{answer, tools, page}`) e tutte e 6 le `ToolCard` meteo sono già in `ToolCard.kt`. |
| `engine-account`, `engine-account-ui`, `engine-sync` | Assenti | **Integrazione completa (Fase 7, D-02 & D-03)** — riga/avatar Account Pampa, aspetto condiviso (`updateFromApp`/`followShared`), **Luoghi comuni** (`Casa`, `Lavoro`, `Scuola` con `Places.ASK`), **Backup cifrato E2E** (`PampaBackupSource`), **Sync live multi-dispositivo** (`engine-sync` via `FW-01` in R36), **famiglie d'icone Pampa Store** (`ICON_SET`) | `FW-01` inviata a `[Fluid engine v4]` per aggiungere `sync.data` a `dev.pampa.fluidweather`. |
| `engine-map` | Assente (`feature-radar` usa MapLibre 13.7.1 direttamente) | **Unificazione su `FluidMap` (Fase 3, D-05)** — richiesta `FW-02` inviata a `[Fluid engine v4]` per hook layer raster dinamici (`BelowLabels`, multi-frame opacity 0ms) su `FluidMapLibreEngine`; migrazione integrale di `RadarMap` sopra `engine-map` (`FluidMap` + `FluidMapGlassHost` + `FluidMapControls` + `FluidGlassButtonGroup` + popover `MORPH`) | Unificazione post-R36 (`FW-02`); nell'attesa portiamo avanti Fasi 0, 1, 2, 4, 5, 6 senza attese. |
| `engine-feedback` | Assente (`CrashLog` custom) | **Incluso (Fase 7, D-03)** — «Segnala un problema» in Informazioni (leggero dopo F8.69) | Confermato da Alessio. |

---

## 3. Piano Dettagliato a Fasi

Ogni fase sostanziale segue rigorosamente:
- **TDD rosso → verde** sui casi nuovi e sulle regressioni note;
- Build e test esclusivamente tramite **`gradle-slots` MCP** (`--max-workers=2`, `-Pkotlin.daemon.jvmargs=-Xmx4096m`, `JAVA_TOOL_OPTIONS="-Duser.language=it -Duser.country=IT"`);
- **Verifica `SECRET_HITS=0`** prima di ogni commit;
- **Review indipendente obbligatoria** da parte di un agente fresco di **modello diverso** dall'autore (accessibilità 200%, RTL, chiaro/scuro, conformità regole 4.0).

---

### Fase 0 — Fondamenta Tecniche & Aggancio Pulito a Fluid Engine 4.0 R35
**Obiettivo:** far compilare e passare il 100% dei test esistenti su Engine `4.0.0-dev` (commit `5616b73c`) senza cambiare ancora la UX, risolvendo tutti i blocchi critici e i bug di base.

- **0.1 Repo & Build hygiene:**
  - Normalizzare `gradlew` LF (`chmod +x gradlew`) e aggiungere `gradlew text eol=lf` in `.gitattributes`.
  - Aggiornare `engine.properties` (`engine.version=4.0.0-dev`, `engine.commit=5616b73c`, `engine.modules` con `engine-vault`).
  - Aggiungere `engine-vault` in `settings.gradle` e verificare configurazione con `gradle-slots`.
- **0.2 Fix breaking & regressioni immediate 4.0:**
  - `HapticsLabScreen.kt` + `HapticsTest`: aggiungere `FluidHapticEvent.KeyTap` e `KeyRepeat` (IT/EN).
  - `core-ai/.../grounding/ChatGrounding.kt`: neutralizzare `Exchange.messages`/`fence` in `commitGroundedHistory()` + `longHistory = false` in `WeatherOrchestrator.config`, con test di regressione dedicato (`ChatGroundingLongHistoryTest`).
  - `core-ui/.../FluidWeatherLabels.kt`: eliminare la sovrascrittura parziale di `FluidLabels` affidandosi al nuovo `LocalFluidLabels` 4.0 (`F8.119`), con test IT/EN sui campi 4.0.
  - `feature-assistant/.../AiUiStrings.kt` + `AiUiStringsTest`: migrare su `FluidAssistantStrings.of(fluidLanguage())` / `FluidAiSettingsStrings.of(fluidLanguage())` mantenendo solo gli override di dominio meteo (e terminologia **Aria / PampAI** di `F9.11`).
- **0.3 Fix infrastruttura `MainActivity`, temi annidati & sicurezza chiavi:**
  - `MainActivity.kt`: aggiungere `if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false`, leggere `engineSettingsStore.lastKnown()` per eliminare il flash iniziale, fissare `themes.xml` (rimuovere `windowLightStatusBar=true` su splash nero e attributi deprecati API 35), dare superficie esplicita a `ReleaseGateScreen`.
  - Propagare le preferenze reali (`hapticsEnabled`, `hapticsStrength`, `glassPreference`, `amoledEnabled`) nei `FluidTheme` annidati di `HomeScreen`, `RadarScreen`, `OnboardingScreen`, e passare `systemBars = !coveredByPage` su `HomeScreen`.
  - Migrare `ProviderKeysStore` (`core-data`) su `engine-vault` (`VaultAccess.Device()`) con migrazione automatica una tantum dal vecchio DataStore `provider_keys` in chiaro + test unitari.
  - Ripulire warning/import inutilizzati e i `@Suppress("DEPRECATION")` evitabili (`Geocoder` API 33+, `TRIM_MEMORY_UI_HIDDEN`).
- **Verifica & Gate:** build `:app:assembleDebug`, tutta la suite JVM (`testDebugUnitTest :core-model:test :nowcast:test :testbench:test`) 100% verde + review indipendente.

---

### Fase 1 — Rinnovamento Home, Cielo, Vetro Liquid 4.0 e Fogli Dettaglio
**Obiettivo:** portare l'esperienza principale di FluidWeather al livello Liquid Glass 4.0 + Salto Estetico R35, risolvendo il debito di `BlackSheet`, `HomeFloatingBar`, `LocationPane` e l'interazione vetro/cielo.

- **1.1 Vetro Liquid 4.0 sulla Home (`WeatherScene` + `GlassTile`):**
  - Verificare resa, legibilità e prestazioni delle 9 `GlassTile` con `FluidGlassModel.Liquid` sopra `WeatherScene` (30 Hz): ottimizzare cattura sfondo vivo (decoupling stile `F7.38` + `GlassAmbientFrames` / `resampleIntervalMillis` e rispetto `EngineSettings.glassPreference` / `GlassPolicy`).
  - Rimuovere i 5 `.sp` hardcoded in `feature-home` sostituendoli con `FluidTextStyles` / scala tipografica coerente (incluso supporto 200% font scale senza tagli).
  - Aggiungere `FluidGlassBadge` per stati freschezza/parzialità/allerta (`HomeRainOverview`, `HomeGlanceContent`, `BarometerAlertRow`).
- **1.2 `HomeFloatingBar` & `LocationPane` (Salto Estetico R35):**
  - Aggiornare `HomeFloatingBar` con i tasti 0-lag R35 (`F8.137`), `FluidGlassButtonGroup` per il cluster destro (Assistente + Menu) o `FluidDropletActionButton`, e popover `MORPH` (`F8.140`) per il menu rapido (Benchmark, Segnalazione, Impostazioni).
  - Rinnovare **`LocationPane`** con **`FluidExpandableSearch`** / **`FluidTextField` con goccia `×` su `GlassBody8`** (`F8.142`), correggendo il bersaglio rimozione località da `28.dp` a ≥ `48.dp` (accessibilità) e aggiungendo feedback aptico/errore `FluidInputErrorPill`.
- **1.3 Fogli dettaglio: da `BlackSheet` (M3 `ModalBottomSheet`) a `FluidGlassSheet` 4.0 (a detent) + R35:**
  - Migrare i fogli dettaglio (`Nowcast`, `Hourly`, `Daily`, `Precipitation`, `Pressure`, `AirQuality`, `Sun`, `Moon`, `Details`, `Benchmark`, `Report`) da M3 `ModalBottomSheet` a `FluidGlassSheet` (`Medium`/`Large`, vetro liquido sopra il cielo a mezza altezza → superficie opaca salendo) **oppure** mantenere una variante dark-tinted su `FluidGlassSheet` coerente con l'identità meteo *(decisione da confermare con Alessio in §4)*.
  - Sostituire `ChipRow` e `SheetChip` duplicati con **`FluidGlassTabs`** (`F8.135`) in `PressurePage`, `MoonPage`, `PrecipitationPage` e `BenchmarkScreen` (risolvendo anche l'overflow delle `Row` non scorrevoli in `BenchmarkScreen`).
  - **`ReportSheet` (`feature-report`):** correggere doppio `.background` → bordo/superficie Fluid, usare `fluidPressable`, e gratificare l'invio dell'osservazione con **`FluidSweep` / `FluidFullScreenConfirmation`** (`F8.146`)! Aggiungere i primi unit/UI test per `feature-report`.
- **1.4 Set completo `FluidIcons` peso 500:**
  - Migrare le 23 icone già in `engine-ui` a `FluidIcons.*`.
  - Creare `WeatherIcons` (Material Symbols Rounded **peso 500**, stessa geometria e spessore di `FluidIcons`) per le 20 icone meteo di dominio (`AcUnit`, `Air`, `Thunderstorm`, `Umbrella`, `WaterDrop`, `Thermostat`, `Radar`, ecc.), azzerando `Icons.Rounded.*` in tutta l'app.
- **Verifica & Gate:** test contrasto (`WeatherGlassContrastTest` / Robolectric), accessibilità 200%, RTL, chiaro/scuro + review indipendente multi-modello.

---

### Fase 2 — Rinnovamento Impostazioni, Momenti, Onboarding & Salto Estetico R35
**Obiettivo:** trasformare tutte le 12 schermate di `feature-settings` in un esempio da manuale di Fluid Engine 4.0 R35.

- **`toolbar { }` dichiarata (`F4A.2`/`F4A.3`):**
  - Portare le azioni principali nelle toolbar dichiarate su `RoutineWindowsScreen` (`+ Nuovo` / `Salva`), `DiagnosticsScreen` (`Raffica` / `Test`), `AboutScreen` (`Verifica aggiornamenti`), così le transizioni fra pagine trasformano i vetri in barra sul piano flottante.
- **`FluidSelect` GOOEY (`F8.145`) & `FluidCheckbox` (`F8.135`):**
  - Compattare e modernizzare `UnitsScreen` (5 selettori GOOEY per Temperatura, Vento, Pressione, Precipitazioni, Distanza), `AppearanceScreen` (Tema, Livello vetro, Accento), `EngineAccuracyScreen` (`SamplingMode`), `Updates` (canale `Stable`/`Beta`).
  - In `RoutineWindowsScreen`, rinnovare selezione giorni (con `FluidCheckbox` o chip R35) e **sostituire `android.app.TimePickerDialog`** (in `RoutineWindowsScreen` e `NotificationsSettingsScreen`) con selettori ora Fluid (`FluidDateTimeSheet` / ruota oraria Fluid).
- **`FluidConfirmationDialog` / `FluidAlert` concentrici (`F8.136`) & `FluidSweep` (`F8.146`):**
  - Aggiornare i dialoghi esistenti (`DataPrivacyScreen`, `UpdatePrompt`) e aggiungere conferme distruttive dove oggi mancano (`RoutineWindowsScreen` elimina momento, `DiagnosticsScreen` svuota log crash).
  - Aggiungere `FluidSweep` al completamento della taratura del barometro (`EngineAccuracyScreen` / `HomeScreen`) e all'export CSV riuscito (`DataPrivacyScreen`).
- **`AppearanceScreen` 4.0:**
  - Adottare `fluidAppearanceSection` 4.0 con cursore trasparenza vetro (`glassPreference` F8.134), intensità aptica (`hapticsStrength` F8.66), luce in movimento (`LocalFluidGlassMotionLight` F6.5) e raccordo Pampa Store (`updateFromApp` / `appearanceOrigin` / `followShared`, F8.78).
- **`OnboardingScreen`:**
  - Allineare le righe custom al design system 4.0 (vetro/superfici Fluid, `FluidCheckbox`/`FluidGlassButton`, `FluidIcons` 500) e valutare `FluidWelcomeSheet` / `FluidWelcomePage` (`F8.72`) dove opportuno.
- **`ProvidersScreen`:**
  - Aggiungere `FluidGlassBadge` per stato chiavi (`Keyless` / `Configurata` / `Richiede chiave`) e `FluidDropletActionButton` (`F8.143`) per il test/verifica delle chiavi provider.
- **Verifica & Gate:** nuovi test Robolectric/Compose per le schermate settings + 200% font scale + RTL + chiaro/scuro + review indipendente.

---

### Fase 3 — Radar Meteo 4.0 (MapLibre + Liquid Glass R35)
**Obiettivo:** portare `feature-radar` al livello visivo e prestazionale di Fluid Engine 4.0 senza regredire su RainViewer/OWM.

- **Prestazioni & Vetro su `TextureView`:**
  - Applicare `mapView.setMaximumFps(screenMaximumFps)` (come `FluidMapLibreEngine` in `engine-map`, dimezzando il consumo CPU/GPU su display 120 Hz).
  - Agganciare `glassBackdropSource` alla `MapView` (`TextureView`) così tutti i comandi del radar (Close, Layer, Posizione, Timeline, Legenda) rifrangano davvero la mappa sotto (oggi `chromeBackdrop` è vuoto!).
- **Controlli R35 sul Radar:**
  - Raggruppare i comandi laterali in un **`FluidGlassButtonGroup`** (stile `FluidMapControls` di Mappe iOS 26: Layer + Posizione + Bussola se ruotata).
  - Aggiornare il selettore layer (Precipitazioni, Temperatura, Vento, Qualità aria) al popover **`MORPH`** 4.0 con `FluidGlassBadge` per layer disponibili/BYOK e `FluidIcons` peso 500.
  - Sostituire `RadarPalette` hardcoded con ruoli del tema Fluid + attribuzione mappa compatta in stile `engine-map` (`FluidMapAttribution` su una riga, scalabile max 1,3×) e `FluidMapLicenses` in `AboutScreen`.
  - *(Se approvato da Alessio)* integrare `engine-map` anche per **`FluidMapPostcard`** (mini-mappa ferma nella scheda località / dettagli) o aprire richiesta API raster a `[Fluid engine v4]`.
- **Verifica & Gate:** unit + UI test `RadarScreen` (oggi assenti), test chiaro/scuro/200%/RTL + review indipendente.

---

### Fase 4 — Notifiche & Live Updates su `engine-notify`
**Obiettivo:** migrare le notifiche di sistema e i servizi in primo piano su `engine-notify`, mantenendo 100% intatta la logica meteorologica di `AlertPolicy`.

- Aggiungere `engine-notify` in `settings.gradle`, `engine.properties`, `core-cycle`, `core-sensor`, `app`.
- Installare `FluidNotify.install(...)` in `FluidWeatherApp.onCreate`, **preservando i 4 ID canale storici** (`nowcast-alert`, `precipitation`, `official-alerts`, `daily-summary`) con descrizioni chiare IT/EN.
- Migrare **`CalibrationService`** (barra taratura barometro 10 min) e **`SurveillanceService`** (sorveglianza barometrica attiva) su **`FluidLiveUpdates.foreground(...)`**: diventano **Live Update nativi su Android 16** (e notifiche di avanzamento pulite con icona app su Android 8–15, eliminando `android.R.drawable.ic_menu_compass`).
- Migrare `SystemNotifier` su `FluidNotify.post(FluidNotifyMessage(...))` con:
  - controllo per singolo canale (`canPost(channelId)` / `FluidNotifyResult`);
  - deep-link diretti (`open = AppDeepLink.*`) e `FluidNotify.get(this).handleIntent(intent)` in `MainActivity`;
  - azioni rapide utili (es. «Apri radar» / «Segnala meteo» sulle allerte pioggia).
- Integrare in `NotificationsSettingsScreen` i controlli di **`FluidNotificationHealthPage`** («Le notifiche non arrivano?», fondamentale per Samsung "App in sospensione", canali spenti, batteria, allarmi esatti, Live Updates) e l'opzione **Riepilogo programmato** (spento di serie) per notifiche non urgenti.
- Rafforzare `CycleBootReceiver` aggiungendo `TIME_SET`, `TIMEZONE_CHANGED`, `MY_PACKAGE_REPLACED` per non perdere mai il riepilogo giornaliero.
- Integrare `EngineNetwork` / `EngineConditions` (`engine-net` 4.0) per gestire rete a consumo/risparmio dati nel ciclo background (con fallback sicuro su VPN).
- **Verifica & Gate:** test Robolectric su canali, Live Updates, ripristino boot/fuso, permessi negati + review indipendente.

---

### Fase 5 — Widget Glance 4.0 & Vetrina in-app (`engine-widget`)
**Obiettivo:** completare l'allineamento dei widget Glance a `engine-widget` 4.0, risolvere la scarsa scopribilità e sistemare le anteprime del launcher.

- **Anteprime vere per il launcher (fix One UI / Android 12–16):**
  - Sostituire lo scheletro vuoto `appwidget_initial.xml` usato come `previewLayout` con un vero layout XML di anteprima realistico (`values/` + `values-night/`, sole viste ammesse da `RemoteViews`, `maxLines="1"` + `ellipsize="end"` come da regola `F8.25d`) e generare `android:previewImage` per API < 31.
  - Aggiungere un test Robolectric che gonfia `RemoteViews(packageName, previewLayout).apply(...)` per verificarne la validità al PC.
- **Vetrina Widget in-app (`FluidWidgetShowcase`):**
  - Nuova schermata/sezione **"Widget schermata Home"** raggiungibile da `SettingsScreen` / `AppearanceScreen`, basata su `FluidWidgetShowcase` con anteprime Glance reali sfogliabili per taglia (`Small`, `Square`, `Medium`, `Large`, `Expanded`), sfondo `home = { WeatherScene(...) }` e pulsante «Aggiungi alla Home» (`requestPinAppWidget`).
- **Allineamento tema/accenti 4.0:**
  - Mantenere lo stile distintivo "Cielo dipinto" come default e integrare accenti/pillole/contrasto coerenti con `engineWidgetPalette` (oppure aggiungere opzione stile "Cielo" vs "Tema app", evitando comunque ridisegni inutili su cambi tema se non usati).
  - *(Facoltativo su conferma)* Valutare `FluidQuickTileCard` in Impostazioni per un riquadro Impostazioni rapide (es. "Aggiorna meteo" o "Segnala meteo").
- **Verifica & Gate:** test Robolectric + test responsive `feature-appwidget` + review indipendente.

---

### Fase 6 — Ecosistema IA 4.0: Ponte v2, Schede Strutturate di Aria & "Chiedi ad Aria"
**Obiettivo:** fare di FluidWeather un cittadino di serie A nell'ecosistema **PampAI / Aria** (R35), potenziando sia il ponte federato sia l'esperienza in-app.

- **6.1 Ponte Federato v2 + 6 Schede `ToolCard` (`F8.124`):**
  - Rifare `BridgedTool` in `WeatherToolHostProvider.kt` usando **`DelegatingAiTool`** (`F8.138`), propagando `run(args, ctx, execution)` (`operationId` obbligatorio per le 6 scritture!) e implementando **`describe(args, ctx)`** su tutte le 6 scritture confermate (`avvia_raffica`, `registra_osservazione`, `salva_luogo`, `localita_rimuovi`, `osservazione_elimina`, `calibrazione_stato`).
  - Emettere `ToolResultDetails(ToolOutcome.COMPLETED, card = ...)` validato con `card.validated()` per tutte e **6 le viste canoniche** di `ToolCard.kt`:
    1. `weather/now` (da `adesso`)
    2. `weather/hours` (da `previsione_oraria`, `pioggia_prossime_ore`)
    3. `weather/day` (da `giorno_dettaglio` / `previsione_giorni` singolo giorno)
    4. `weather/week` (da `previsione_giorni` multi-giorno)
    5. `weather/alert` (da `allerte_ufficiali`)
    6. `places/place` (da `cerca_luogo` / `WeatherPlaceResolver`)
  - Esporre `AiStatusPhrases` / `ToolResultDetails` completi e verificare con `AiAssistHostFixtures` (`F8.122`).
- **6.2 Integrazione "Chiedi ad Aria" (`AiAssistClient`, protocollo 3/5) + BYOK 4.0:**
  - Integrare `AiAssistClient` con `AiAssistEntry.of(status)` (tasto mai nascosto, con stati «Installa PampAI» / «Aggiorna PampAI» / «Apri PampAI»), consenso pagina tramite `consentIntent()`, contesto **`AiAssistPage`** dinamico dalla località e dalla scheda/dettaglio aperto (titolo, condizioni, pioggia, allerte, nowcast, entro 2.400 caratteri), **`FluidComposerPagePill`** e **`FluidAssistantReasoning`** («Ci ho lavorato X s», passi raggruppati, frasi fisse «Leggo il meteo»).
  - Aggiornare la modalità BYOK interna alle novità `engine-ai-ui` 4.0 (M7 testo che appare carattere per carattere, Perla di Aria `FluidAriaMark`, `FluidAiKeySetup` leggibile al 200% di `F8.153`, `AiFreeOnly` di `F8.138`/`F8.153`) e rispettare rigorosamente `F9.11` (**Aria** = assistente, **PampAI** = app).
  - *(Modalità scelta tra Ibrida / PampAI-first / Solo BYOK+Bridge da confermare con Alessio in §4.)*
- **Verifica & Gate:** test `ToolCard.validate()` su tutte e 6 le viste, test `BridgedTool` con `ToolExecution` e `describe`, test grounding `ChatGrounding`, test `AiAssistClient` + review indipendente.

---

### Fase 7 — Account Pampa, Luoghi Comuni, Backup / Sync & Feedback
**Obiettivo:** integrare FluidWeather nell'Account Pampa (aspetto condiviso, luoghi, backup cifrato, eventuale sync live multi-dispositivo).

- **7.1 Account Pampa & Aspetto Condiviso (`engine-account` + `engine-account-ui`):**
  - Aggiungere `PampaAccountRow()` in cima a `SettingsScreen` (e/o avatar `PampaAccountAvatar` + `rememberPampaAccountMenuAction()` nel menu/toolbar).
  - Agganciare `EngineSettingsStore.updateFromApp(...)`, `appearanceOrigin`, `followShared()` in `AppearanceScreen` (`F8.78`/`F10.8`).
  - Registrare `PampaAccount.onWiped(context)` in `FluidWeatherApp` per pulire eventuali dati/token legati all'account su uscita da remoto.
- **7.2 Luoghi Comuni dell'Account (`PampaAccount.places` — `Places.ASK` già attivo!):**
  - Offrire in `LocationPane` (e/o Impostazioni) l'accesso opt-in ai luoghi comuni dell'Account Pampa (**Casa, Scuola, Lavoro**) tramite `PampaAccount.placesRequestIntent(context)` (`StartActivityForResult`), evitando all'utente di doverli cercare manualmente su ogni dispositivo.
- **7.3 Backup cifrato E2E (`PampaBackupSource`) e/o Sync Live (`engine-sync`):**
  - **Backup (`sync.backup`, già pronto nel contratto Store):** implementare `PampaBackupSource` con `PampaBackupFormat` per salvare e ripristinare al primo avvio (`PampaAccount.availableBackups`): località salvate (`saved_locations`), Momenti (`routine_windows`), unità (`units`), preferenze notifiche, ordine tessere Home (`HomeLayoutStore`), preferenze campionamento/fusione — escludendo cache, DB storico barometro e chiavi API!
  - **Sync live (`engine-sync`, se approvato da Alessio):** sincronizzare in tempo reale località salvate, Momenti e preferenze tra dispositivi (richiede prima l'aggiunta di `sync.data` per `dev.pampa.fluidweather` in `AppPolicy` / `apps.json` coordinandoci sul thread `[Fluid engine v4]`).
- **7.4 Opzionali ecosistema (su conferma Alessio):**
  - Famiglie d'icone Pampa Store (`<activity-alias>` `default`/`tinted`/`dark`/`clear` con `dev.pampa.account.ICON_SET`).
  - `engine-feedback` («Segnala un problema» in Informazioni, con ZIP pulito + issue GitHub).
- **Verifica & Gate:** test con `engine-account-testing` / fake Store (stati `NoStore`, `SignedOut`, `SignedIn`, `wiped`, backup round-trip, permessi luoghi) + review indipendente.

---

### Fase 8 — Qualità Finale, Verifica Dispositivo Reale (Tab S9) & Registrazione Video README
**Obiettivo:** collaudo rigoroso sull'hardware vero, misura prestazioni Liquid Glass su cielo animato, aggiornamento documentazione e rilascio pulito.

- **8.1 Verifiche statiche e suite completa sulla VM Cloud:**
  - `engine-doctor` verde su `engine.properties` + `engine/` (commit `5616b73c`).
  - Suite completa JVM + Robolectric verde (inclusi test accessibilità 200%, RTL, chiaro/scuro, contrasto, migrazioni Room, `SECRET_HITS=0`).
  - Build release (`minifyEnabled true`, `shrinkResources true`) senza errori ProGuard/R8.
- **8.2 Verifica sul Tab S9 (`R52X50DKRBW`) via agente su PC locale (`GPT-6.2 Sol xhigh`):**
  - Prenotazione finestra Tab S9 sul thread `[Fluid engine v4]` (pre/post-check in sola lettura, mai toccare `OctarineActivity`).
  - Installazione APK sul Tab S9, collaudo `dumpsys gfxinfo framestats` (Home con cielo vivo + 9 `GlassTile` `Liquid`, Radar `TextureView` a 120 Hz, fogli `FluidGlassSheet`, transizioni `FluidNavHost` + `toolbar { }`, popover `MORPH`, `FluidSelect` GOOEY, `FluidExpandableSearch`, `FluidSweep`).
  - Verifica widget Glance sulla Home reale + vetrina `FluidWidgetShowcase` + Live Updates di taratura/sorveglianza + ponte PampAI con le 6 schede `ToolCard` + "Chiedi ad Aria".
  - Registrazioni video `screenrecord` (ispezionate tramite `google/gemini-4-neon` su OpenRouter, frame estratti con `-fps_mode passthrough`) per verificare assenza lampi/scatti e produrre le clip/anteprime aggiornate per `README.md`.
- **8.3 Chiusura e Documentazione:**
  - Aggiornamento `README.md`, `STATO.md`, crediti/licenze in `AboutScreen` (incl. eventuali nuovi moduli) e review finale indipendente prima del merge/release.

---

## 4. Decisioni Confermate da Alessio (2026-12-07)

| ID | Ambito | Scelta Confermata |
|---|---|---|
| **D-01** | Assistente IA (Fase 6) | **PampAI-first:** migrare la chat in-app su **«Chiedi ad Aria»** (`AiAssistClient` + `AiAssistPage` + `FluidAssistantReasoning` + `F9.11`) rimuovendo il BYOK LLM locale; potenziare il ponte `WeatherToolHostProvider` a v2 con `DelegatingAiTool`, `describe` e tutte e **6 le schede `ToolCard`**. Mantenere il riepilogo locale deterministico senza IA. |
| **D-02** | Account Pampa & Sync (Fase 7) | **Integrazione completa:** Account Pampa + Aspetto condiviso (`updateFromApp`/`followShared`) + Luoghi comuni (`Casa/Lavoro/Scuola`) + Backup cifrato (`PampaBackupSource`) + richiesta **`FW-01` (`sync.data`)** su `[Fluid engine v4]` per **`engine-sync` live** multi-dispositivo. |
| **D-03** | Opzionali ecosistema (Fase 7) | **Entrambi:** `engine-feedback` («Segnala un problema» in Informazioni) + **famiglie d'icone Pampa Store** (`default`/`tinted`/`dark`/`clear` con `dev.pampa.account.ICON_SET`). |
| **D-04** | Fogli dettaglio Home (Fase 1) | **Migrare `BlackSheet` → `FluidGlassSheet` 4.0 a detent** (vetro liquido a mezza altezza sopra il cielo, scuro opaco a schermo intero). |
| **D-05** | Radar & `engine-map` (Fase 3) | **Richiesta `FW-02`** (hook layer raster su `engine-map`) inviata a `[Fluid engine v4]` per **unificare `RadarMap` integralmente sopra `FluidMap`** appena arriva R36. *(Ordine esecuzione: Fasi 0 → 1 → 2 → 4 → 5 → 6 prima, poi Fase 3 e 7 con R36.)* |
| **D-06** | Widget Glance (Fase 5) | **Preview launcher reali** (`previewLayout`/`previewImage`) + **vetrina `FluidWidgetShowcase`** in-app + stile **«Cielo dipinto» (default)** e opzione **«Tema app»** (`engineWidgetPalette`). |
| **D-07** | Nowcast v2 vs v3 | **Lasciare `AppGraph.kt:260` invariato (v2)** durante la migrazione per non mescolare modello meteo e rinnovamento engine. |
