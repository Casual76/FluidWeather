# Stato Migrazione FluidWeather → Fluid Engine 4.0 (R35+)

**Ultimo aggiornamento:** 2026-12-08  
**Branch:** `t3/fluid-engine-r35-migration` (base `a407378`, release stable `2.1.3` / `versionCode 24`)  
**Submodule `engine/`:** agganciato a **`5616b73c29e1872aaee6a30436ce9ab4d1bf52db`** (`4.0.0-dev` / R35, `origin/t3/liquid-glass-engine`)  
**Ambiente:** VM Cloud Linux (64 GiB RAM / 0 swap, `gradle-slots` MCP obbligatorio, no `/dev/kvm`, Tab S9 `R52X50DKRBW` via PC locale `0c1f503b-15df-4bc4-b7b1-2a6da10718fe`).

---

## Avanzamento Fasi

Ordine ottimizzato per procedere senza attese mentre `[Fluid engine v4]` prepara R36 (`FW-01`..`FW-04`): **Fase 0 → Fase 1 → Fase 2 → Fase 4 → Fase 5 → Fase 6 → Fase 7a (su R35) → Fase 7b (`engine-sync` + `FW-03`/`FW-04`) + Fase 3 (`engine-map`) su R36 → Fase 8 (Tab S9)**.

| Fase | Titolo | Stato | Autore | Reviewer Indipendente | Note |
|---|---|---|---|---|---|
| **Audit** | Ispezione repo, update `engine/` a R35, lettura `SKILL.md` + `CHANGELOG.md`, `PIANO.md` & `STATO.md`, conferma Alessio | ✅ Completata | Gemini 4 Neon (XHigh) + 2 auditor | — | Tutte le 7 decisioni D-01..D-07 approvate |
| **Fase 0** | Fondamenta tecniche, `.gitattributes`, `engine-vault`, fix breaking 4.0 (`HapticsLab`, `ChatGrounding`, `FluidLabels`, `AiUiStrings`, `MainActivity`, temi annidati + `DarkSkySystemBarsEffect`, `ProviderKeysStore` cifrato) | ✅ Completata | Gemini 4 Neon (XHigh) | Codex GPT-6.2 Sol (xhigh) | `:app:assembleDebug` + 1.363/1.363 test verdi su tutti i 18 moduli, `SECRET_HITS=0` |
| **Fase 1** | Home `Liquid` 4.0, `FluidGlassSheet` a detent (da `BlackSheet`), `HomeFloatingBar`, `LocationPane` (`FluidExpandableSearch`), `FluidGlassTabs`, `ReportSheet` (`FluidSweep`), `FluidIcons` 500 + `WeatherIcons` 500 | ✅ Completata | Gemini 4 Neon (XHigh) | Claude Opus 5.5 (xhigh) | `:app:assembleDebug` + `:app:compileDebugAndroidTestKotlin` + 1.365/1.365 test unitari verdi, `gen_fluid_icons.py --check` OK (18 icone), `0` icone Material, `SECRET_HITS=0`. Da verificare su Tab S9 in Fase 8: contrasto `FluidGlassSheet` a `Medium` su cielo diurno luminoso, `PressureGapQualityTest`/`WeatherDetailSurfaceTest` su host reale, `gfxinfo framestats` apertura Orario/Giornaliero. |
| **Fase 2** | Impostazioni R35 (`toolbar { }`, `FluidSelect`, `FluidCheckbox`, `FluidConfirmationDialog`, selettore ora Fluid, `AppearanceScreen` 4.0, Onboarding, `ProvidersScreen`) | ✅ Completata | Gemini 4 Neon (XHigh) | Codex GPT-6.2 Sol (xhigh) | `:app:assembleDebug` + `:app:compileDebugAndroidTestKotlin` + 1.368/1.368 test unitari verdi (parità IT/EN `core-strings` + `TimePickerSessionTest`), 0 `TimePickerDialog` nativi, host radice `FluidChromeController`/`FluidGlassModalHost`/`FluidSelectHost`, `SECRET_HITS=0` |
| **Fase 4** | Notifiche & Live Updates su `engine-notify` (4 canali preservati, `CalibrationService`/`SurveillanceService` Live Updates Android 16, pagina health, `CycleBootReceiver`) | ✅ Completata | Gemini 4 Neon (XHigh) | Claude Opus 5.5 (xhigh) | `:app:assembleDebug` + `:app:compileDebugAndroidTestKotlin` + 1.384/1.384 test unitari verdi, `SECRET_HITS=0`. Fix post-review: guard `savedInstanceState`/`FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY` in `MainActivity`, riallineamento conto alla rovescia e `time = null` in fase stima (`CalibrationService`), snooze 2h «Ferma per ora» (`SurveillanceService`), deduplica notifiche numeriche legacy, `EngineConditions.install`. |
| **Fase 5** | Widget Glance 4.0 (`previewLayout`/`previewImage`, `FluidWidgetShowcase` in-app, stile «Cielo dipinto» + opzione «Tema app») | ✅ Completata | Gemini 4 Neon (XHigh) | Codex GPT-6.2 Sol (xhigh) | `:app:assembleDebug` + `:app:compileDebugAndroidTestKotlin` + 1.411/1.411 test verdi (`@GraphicsMode(NATIVE)` su API 26/30/34: altezza naturale ≤ 110 dp a 1,3× senza compressione, contrasto WCAG su tutte le palette + hex legacy, bucket AOSP `ceil+1`, sessione Glance reattiva con `AppWidgetRefreshBus` multi-sessione resistente a data wipe, coda `WidgetStyleSaver` sotto Mutex con recovery I/O), `SECRET_HITS=0`. |
| **Fase 6** | Ecosistema IA 4.0 **PampAI-first** («Chiedi ad Aria» con `FluidAskAria` + `AiAssistClient` + `AiAssistPage` + rimozione BYOK LLM locale + ponte v2 `DelegatingAiTool` + `describe` + 6 `ToolCard` `weather/*` & `places/place`) | ✅ Completata | Gemini 4 Neon (XHigh) | Claude Opus 5.5 (xhigh) | `:app:assembleDebug` + `:app:testDebugUnitTest` + `:app:compileDebugAndroidTestKotlin` + 1.386/1.386 test verdi (inclusi Robolectric `WeatherToolsEndToEndCardsTest` & `AriaAskOverlayUiTest`), 0 `RECORD_AUDIO`, 47/47 `aria.xml` IT/EN, pulizia idempotente `LegacyByokCleanup`, `resolveTarget()` unificato su `describe`/`execute`, `SECRET_HITS=0`. |
| **Fase 7a** | Ecosistema Pampa su R35: `engine-account` + `engine-account-ui` (`PampaAccountRow`, aspetto condiviso, Luoghi comuni `Places.ASK`, backup cifrato E2E `PampaBackupSource`/`PampaBackupFormat` + trasporto reale `sync.backup` + WAL/rollback/recovery fail-closed + `PRAGMA synchronous = FULL` per-connessione + `PampaAccount.onWiped`), `engine-feedback` leggero (`FluidFeedbackHost` + `WeatherReportSection` senza PII + `FeedbackStorageBarrier`), 4 famiglie icone Pampa Store (`ICON_SET`) | ✅ Completata | Gemini 4 Neon (XHigh) | Codex GPT-6.2 Sol (xhigh) — Round 23 GO | `:app:assembleDebug` + `:app:compileDebugAndroidTestKotlin` + **1.476/1.476** test verdi su tutti i 19 moduli (`fw-phase7a-44`, 0 fail/error/skip), EN=1.628 IT=1.628 (`DIFF=0`), `ENGINE_DIRTY=0`, `SECRET_HITS=0`. Review finale GO: `[Phase 7a Round 23 Review (Codex GPT-6.2 Sol xhigh)](t3-thread://v2/e65e3032-3940-4033-bd91-d85f785c8115/thread:delegated-task:command%3Amcp%3A2f003f2e-920f-4cde-a131-9577ad3ab776%3Adelegate-task%3A5c8c4205-288c-458c-ae5a-e22e03e04fa6)`. |
| **Fase 7b** | **`engine-sync`** live multi-dispositivo (`FW-01`) + adozione `FW-03` (`FluidFeedbackState.resetOnWipe()`) e `FW-04` (`PampaAccount.syncRemoteWipe()`) su R36 | ⏳ Confermata in R36 (`FW-01`, `FW-03`, `FW-04`) | — | — | Confermata da `[Fluid engine v4]` per R36 |
| **Fase 3** | Radar Meteo unificato su **`engine-map` (`FluidMap`)** (attende `FW-02` in R36) | ⏳ Confermata in R36 (`FW-02`) | — | — | Confermata da `[Fluid engine v4]` per R36 |
| **Fase 8** | Verifica finale su Tab S9 (`R52X50DKRBW` via PC locale `GPT-6.2 Sol xhigh`), framestats/video README, `engine-doctor`, release prep | ⏳ In coda | — | — | — |

---

## Decisioni Confermate da Alessio (2026-12-07)

- [x] **D-01 (IA):** **PampAI-first** — migra chat in-app su «Chiedi ad Aria» rimuovendo BYOK LLM locale; mantieni riepilogo deterministico locale; ponte v2 + 6 `ToolCard`.
- [x] **D-02 (Account & Sync):** Account Pampa + Aspetto condiviso + Luoghi comuni (`Casa/Lavoro/Scuola`) + Backup cifrato + `engine-sync` live multi-dispositivo (richiesta `FW-01` per `sync.data`).
- [x] **D-03 (Opzionali ecosistema):** `engine-feedback` («Segnala un problema») + famiglie d'icone Pampa Store (`default`/`tinted`/`dark`/`clear`).
- [x] **D-04 (Fogli dettaglio Home):** Migrazione `BlackSheet` → `FluidGlassSheet` 4.0 a detent.
- [x] **D-05 (Radar & `engine-map`):** Richiesta `FW-02` (hook layer raster su `engine-map`) e unificazione `RadarMap` su `FluidMap`.
- [x] **D-06 (Widget Glance):** Preview launcher reali + `FluidWidgetShowcase` + stile «Cielo dipinto» (default) e opzione «Tema app».
- [x] **D-07 (Nowcast v2 vs v3):** Lasciare `AppGraph.kt:260` invariato (v2) durante la migrazione engine.

---

## Coordinamento con `[Fluid engine v4]`

- **`FW-01`** (**CONFERMATA in R36**, 2026-12-07): `sync.data` abilitato per `dev.pampa.fluidweather` in `engine-account-host` (`AppPolicy.DEFAULT` + `contract/apps.json` + server `Pampa-account`).
- **`FW-02`** (**CONFERMATA in R36**, 2026-12-07): `FluidMapRasterLayer` (`id`, `tileUrlTemplate`, `opacity`, `maxZoom`, `tileSize`, `fadeDurationMillis`, `opacityTransitionMillis`, `placement: BelowLabels | Top`) + `rasterLayers` + `onStyleLoadFailed` in `engine-map` (`FluidMap` / `FluidMapLibreEngine` + `FluidSketchMapEngine`).
- **`FW-03`** (**CONFERMATA in R36**, 2026-12-08): `FluidFeedbackState.resetOnWipe()` / `resetAndAwaitExports()` + cancellazione cooperativa e cleanup in `FluidFeedbackFile.writeToFile` / `saveToDownloads`.
- **`FW-04`** (**CONFERMATA in R36**, 2026-12-08): API retrocompatibile conclusiva in `engine-account` (`PampaAccount.syncRemoteWipe(context)` / `refreshResult()` → `Confirmed(state)` | `Inconclusive` | `PendingWipe`) per distinguere `METHOD_STATE` live senza `remoteExitAt` pendente da IPC fallito o `wipeLocked()` incompleto.
