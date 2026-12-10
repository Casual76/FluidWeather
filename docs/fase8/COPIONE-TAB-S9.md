# Fase 8 · Copione per il Tab S9 (`R52X50DKRBW`)

Il copione delle verifiche dal vero di FluidWeather dopo l'adozione di Fluid Engine **R37 `c88891c6`**. Lo esegue l'agente sul PC
(Claude Opus 5.5, `claudeAgent_claude_tertiary`) solo dopo il «via» di `[Fluid engine v4]`, in **due blocchi da 45 minuti**,
ciascuno col suo ripristino. Branch `origin/t3/fluid-engine-r35-migration`.

## Regole valide in tutti i blocchi

- **Pacchetto:** si installa solo il build debug **`dev.pampa.fluidweather.debug`** (`applicationIdSuffix '.debug'`).
  L'app `dev.pampa.fluidweather` già presente sul tablet è di Alessio: **non si apre, non si aggiorna, non si disinstalla,
  non si leggono i suoi dati**. Alla fine del blocco B il debug si disinstalla.
- **Mai la PampAI vera** (`dev.pampa.pampai`): niente schede di Aria né «Continua in PampAI» sul tablet, salvo una PampAI di
  prova `dev.pampa.pampai.debug` fornita da PampAI. Senza quella, il punto si fa sull'emulatore o si rimanda.
- **`device_open` prima** di cambiare qualunque impostazione; **dopo `device_close`** si rilegge tutto quello che si è cambiato.
- **Log:** mai `logcat -c`. Solo `adb shell "logcat -d -T '<istante d'inizio>' | grep -E '<filtro>'"`, filtrato **dentro**
  `adb shell`.
- **Niente appunti** (sono sincronizzati con i dispositivi di Alessio).
- **`OctarineActivity` non si tocca.** Se torna davanti da sola e congela l'app: `adb shell am start --user 0 -n
  dev.pampa.fluidweather.debug/dev.pampa.fluidweather.MainActivity`.
- **Niente DeX** sul tablet (solo emulatore, se c'è). **Mai «Forza RTL»**: l'RTL solo con la lingua dell'app.
- **Catture e video: solo l'app.** Niente barra delle notifiche, niente launcher (tranne la pagina nuova del blocco B), niente
  dati di Alessio. La barra di stato si taglia **prima** di mandare un video all'ispezione con `google/gemini-4-neon` su
  OpenRouter.
- **Fine di ogni blocco:** ripristino, rilettura, poi nel thread `[Fluid engine v4]` «**tablet libero**» con l'ora.

## Preparazione (sul PC, senza tablet, prima del «via»)

1. Checkout di `origin/t3/fluid-engine-r35-migration` al commit di questo copione; `git submodule update --init engine`
   (deve dare `c88891c6`).
2. `engine-doctor.ps1`: verde su `engine.properties` (`engine.commit=c88891c6`).
3. Build `:app:assembleDebug` sul PC. APK: `app/build/outputs/apk/debug/app-debug.apk`, `applicationId`
   `dev.pampa.fluidweather.debug`, `versionName 2.1.3`. Si mandano a `[Fluid engine v4]` **percorso, byte e SHA-256**.
4. **Emulatore API 33**, se esiste sul PC (`emulator -list-avds`): installa l'APK e verifica **prima di tutto il cielo AGSL**
   (log `FluidShader` e `LiveSky`: nessun «AGSL rifiutato»; a schermo il cielo vivo, non il Canvas). Sull'emulatore anche:
   DeX/finestre ridimensionabili se disponibili, nota sulle tessere del radar senza rete, e (se c'è una PampAI `.debug`)
   schede di Aria e «Continua in PampAI».

## Blocco A · 45 minuti · cielo, radar, due pannelli, prestazioni, video

**Pre-check in sola lettura** (si annotano i valori, non si cambiano):
`adb devices`; `dumpsys package dev.pampa.fluidweather | grep -E 'versionName|firstInstallTime'` (solo per sapere che c'è);
`settings get system font_scale`; `settings get system accelerometer_rotation`; `settings get system user_rotation`;
`dumpsys battery | grep temperature`; `dumpsys thermalservice | grep -i 'status'`. Se il tablet è caldo, si aspetta.

`device_open`, poi:

1. **Installazione:** `adb install -r app-debug.apk` (solo `.debug`). Avvio con `am start --user 0`.
2. **Cielo AGSL (priorità 1):** Home per 30 s. `logcat -d -T` filtrato su `FluidShader|LiveSky`. Il cielo è vivo (nuvole che si
   muovono, luce del sole). Scrub della pagina oraria: il cielo cambia ora e torna ad «adesso» al rilascio.
3. **Radar R37:**
   - due dita ruotate: la mappa **non** gira; pizzico: zoom; trascinamento: pan;
   - pressione lunga col livello precipitazioni: la sonda si apre sul punto del dito, una vibrazione, nessun tocco dopo;
     con un livello OWM non succede niente;
   - apertura col GPS e con un posto salvato del **debug** (crearne uno di prova, es. «Bologna»): nessun lampo
     sull'Italia col posto salvato.
4. **Due pannelli:** rotazione in orizzontale (se serve, `accelerometer_rotation 0` + `user_rotation 1`, valori annotati):
   Home a sinistra e pagina a destra (≈ 512 + 768 dp). Con un foglio aperto in verticale, ruotare: il foglio diventa la
   pagina di destra; tornando in verticale nessun foglio si apre da solo. Split-screen dell'app con sé stessa o con le
   Impostazioni di sistema: sopra e sotto i 1000 dp il layout cambia senza perdere la pagina.
5. **Prestazioni:** `dumpsys gfxinfo dev.pampa.fluidweather.debug reset`, 60 s di Home e 60 s di radar in riproduzione,
   poi `dumpsys gfxinfo dev.pampa.fluidweather.debug framestats`. Calore: Home ferma 10 minuti, poi `thermalservice` e
   `battery`.
6. **Video per il README** (solo l'app, barra di stato tagliata): Home col cielo vivo (15 s), scrub dell'oraria (10 s),
   radar in riproduzione (15 s), due pannelli in orizzontale (10 s).

**Ripristino A:** rotazione ai valori annotati; app debug lasciata installata per il blocco B (o disinstallata se il blocco
B non è confermato); `device_close`; rilettura di `font_scale`, `accelerometer_rotation`, `user_rotation`; «tablet libero».

## Blocco B · 45 minuti · widget e tile, accessibilità, Laboratorio

**Pre-check in sola lettura:** come in A, più
`settings get secure enabled_accessibility_services`; `settings get secure accessibility_enabled`;
`settings get secure touch_exploration_enabled`; `cmd locale get-app-locales dev.pampa.fluidweather.debug`;
`settings get secure sysui_qs_tiles` (per rimettere la tendina com'era).

`device_open`, poi:

1. **Widget e tile** (permesso di Alessio: **solo una pagina nuova vuota in fondo alla home**):
   - si aggiunge una pagina vuota **in fondo**, senza spostare pagine o icone. Se il launcher non lo permette senza spostare
     niente, il punto si fa sull'emulatore;
   - sulla pagina nuova: «Pioggia prossima ora» (4×2), «Barometro» (2×2), «Adesso» (1×1), «Pioggia sì/no» (2×1), in entrambi
     gli stili; anteprime nel selettore senza «Aggiunta del widget non riuscita»; tocchi (pioggia → Precipitazioni,
     barometro → Pressione);
   - tile «Pioggia» dalle Impostazioni del debug («Impostazioni rapide»): testo con l'orario, tocco che apre la pagina;
   - **alla fine:** tolti i 4 widget e la pagina, tolta la tile (tendina come in `sysui_qs_tiles`). **Una sola** cattura
     della pagina iniziale della home per controllare che sia com'era.
2. **Accessibilità** (pochi minuti):
   - TalkBack acceso dai valori annotati; Home, radar («Mappa del radar», azione di pressione lunga), una scheda del
     Laboratorio; poi i tre valori rimessi **esatti** e controllo con `dumpsys accessibility`;
   - testo al 200% (`settings put system font_scale 2.0`): Home, pagina oraria, Impostazioni notifiche; poi `font_scale`
     al valore annotato;
   - RTL solo per l'app: `cmd locale set-app-locales dev.pampa.fluidweather.debug --locales ar`; Home e radar specchiati;
     poi di nuovo il valore annotato.
3. **Laboratorio:** nel debug, i quattro interruttori del gruppo «Per te»; le schede compaiono in fondo alla Home e si
   aprono a destra in orizzontale; spegnendone uno con la pagina aperta, la pagina si chiude.

**Ripristino B (finale):** `adb uninstall dev.pampa.fluidweather.debug`; `device_close`; rilettura di
`enabled_accessibility_services`, `accessibility_enabled`, `touch_exploration_enabled`, `font_scale`,
`sysui_qs_tiles`, rotazione; `dumpsys package dev.pampa.fluidweather.debug` deve dire che non c'è; l'app di Alessio
`dev.pampa.fluidweather` invariata (stesso `versionName`/`firstInstallTime` del pre-check); «tablet libero».

## Fuori dal tablet

- **DeX:** solo emulatore, se c'è.
- **Schede di Aria e «Continua in PampAI»:** solo con una PampAI `dev.pampa.pampai.debug` (sul tablet, se fornita) o
  sull'emulatore; altrimenti restano da verificare con la release.
- **Errori di rete del radar** (nota sulle tessere, ripiego «Riprova»): solo emulatore, niente modalità aereo sul tablet.

## Rapporto

Per ogni punto: esito (OK / KO / saltato e perché), catture e video ammessi, `framestats` e temperature, log filtrati,
valori del pre-check e del post-check a confronto. Il rapporto va all'orchestratore di FluidWeather; i KO diventano
pacchetti di correzione.
