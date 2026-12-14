# Fase 8 · Copione per il Tab S9 e il Galaxy S25

Copione del 10 dicembre 2026 per FluidWeather con Fluid Engine **R37 `c88891c6`** sul branch
`origin/t3/fluid-engine-r35-migration`: due blocchi da 45 minuti sul tablet e uno sul telefono.
**Finestre concluse.** Per ripetere una prova sul PC serve un nuovo «via» di `[Fluid engine v4]` per quel dispositivo,
con orario, limite di ripristino e APK verificato. Usare il seriale autorizzato per ogni comando adb.

## Regole valide in tutti i blocchi

- **Prima di ogni blocco, in sola lettura:** verificare seriale, utente e pacchetti con
  `adb -s <seriale-autorizzato> shell pm list packages -u dev.pampa.fluidweather`. Se il debug è già presente,
  anche solo come dati conservati, o se l'esito è dubbio, **fermarsi** senza aprire, aggiornare, cancellare o
  disinstallare nulla. Unica eccezione: passaggio diretto A → B della propria installazione, senza intervenuti
  cambi di sessione, confermato dall'engine e con identità dell'installazione verificata.
- **Solo installazione nuova**, con `-R` (vietata la sostituzione). In caso di conflitto fermarsi. Annotare localmente l'installazione
  riuscita e il suo `firstInstallTime`. Niente ripristino di dati precedenti; se compaiono dati o permessi inattesi,
  interrompere le prove senza catture. A fine blocco disinstallare **solo** il debug installato da questa sessione,
  ricontrollando prima identità, seriale e ora di installazione. Se non coincidono, fermarsi e avvisare l'engine.

- **Pacchetto:** si installa solo il build debug **`dev.pampa.fluidweather.debug`** (`applicationIdSuffix '.debug'`).
  L'app `dev.pampa.fluidweather` già presente sul tablet è di Alessio: **non si apre, non si aggiorna, non si disinstalla,
  non si leggono i suoi dati**. Vale sempre il vincolo di proprietà della sessione.
- **Mai la PampAI vera** (`dev.pampa.pampai`): niente schede di Aria né «Continua in PampAI» sul tablet, salvo una PampAI di
  prova `dev.pampa.pampai.debug` fornita da PampAI. Senza quella, il punto si fa sull'emulatore o si rimanda.
- **`device_open` prima** di cambiare qualunque impostazione; **dopo `device_close`** si rilegge tutto quello che si è cambiato.
- **Log:** mai `logcat -c`. Solo dopo aver verificato il PID del debug sul seriale autorizzato
  (`adb -s <seriale-autorizzato> shell pidof -s dev.pampa.fluidweather.debug`). Se il PID cambia, ricontrollarlo;
  se manca, saltare il log. Limitare al periodo di prova, PID e tag pertinenti: ad esempio
  `adb -s <seriale-autorizzato> shell "logcat --pid=<pid-debug> -d -T '<t0>' -s FluidShader LiveSky FluidGlass"`.
  Nel rapporto solo esiti e conteggi. Non copiare log integrali, coordinate, identificativi o valori sensibili.
- **Impostazioni:** confrontare sul PC, senza pubblicare i valori. Non riportare elenchi di servizi, app o tile,
  impronte, orari di installazione o schermate di sistema. Una discrepanza richiede una segnalazione, non la
  riscrittura indiscriminata della configurazione.
- **Niente appunti** (sono sincronizzati con i dispositivi di Alessio).
- **`OctarineActivity` non si tocca.** Se torna davanti da sola e congela l'app: `adb -s <seriale-autorizzato> shell am start --user 0 -n
  dev.pampa.fluidweather.debug/dev.pampa.fluidweather.MainActivity`.
- **Niente DeX** sul tablet (solo emulatore, se c'è). **Mai «Forza RTL»**: l'RTL solo con la lingua dell'app.
- **Catture e video: solo l'app.** Niente barra delle notifiche, niente launcher (tranne la pagina nuova dedicata ai widget), niente
  dati di Alessio. La barra di stato si taglia **prima** di mandare un video all'ispezione con `google/gemini-4-neon` su
  OpenRouter.
- **La posizione di Alessio non esce mai** (catture, video del README e video per Neon sono
  materiale pubblico o esterno). Al permesso di posizione del debug si risponde **«Non consentire»**. Per Home, radar,
  catture e video si usa **solo il posto di prova salvato «Bologna»**. L'apertura del radar **col GPS** si prova solo
  sull'emulatore, con una posizione finta.
- **Mai la tendina aperta e mai catture della tendina** (mostra le notifiche di Alessio). La tile si prova con
  `cmd statusbar` (blocco B).
- **Mai le Impostazioni di sistema in una cattura o in uno split-screen** (in cima mostrano l'account di Alessio).
- **Notifiche a comparsa:** se in una cattura o in un video compare una notifica di un'altra app (heads-up) o un altro
  elemento di sistema, il file si **cancella subito** (non va a Neon né nel rapporto) e la ripresa si rifà.
- **Galaxy S25:** ha la sua sezione in fondo («Telefono · Blocco T»), con le stesse regole più le sue.
- **Fine di ogni blocco:** ripristino, rilettura, poi nel thread `[Fluid engine v4]` «**tablet libero**» con l'ora.

## Preparazione (sul PC, senza tablet, prima del «via»)

1. Checkout di `origin/t3/fluid-engine-r35-migration` al commit di questo copione; `git submodule update --init engine`
   (deve dare `c88891c6`).
2. `engine-doctor.ps1`: verde su `engine.properties` (`engine.commit=c88891c6`).
3. Build `:app:assembleDebug` sul PC tramite `gradle-slots`. APK: `app/build/outputs/apk/debug/app-debug.apk`, `applicationId`
   `dev.pampa.fluidweather.debug`, `versionName 2.1.3`. Si mandano a `[Fluid engine v4]` **percorso, byte e SHA-256**.
4. **Emulatore API 33**, se esiste sul PC (`emulator -list-avds`): installa l'APK e verifica **prima di tutto il cielo AGSL**
   (log `FluidShader` e `LiveSky`: nessun «AGSL rifiutato»; a schermo il cielo vivo, non il Canvas). Sull'emulatore anche:
   DeX/finestre ridimensionabili se disponibili, nota sulle tessere del radar senza rete, e (se c'è una PampAI `.debug`)
   schede di Aria e «Continua in PampAI». Sul PC un AVD API 33 non c'è: si usa `Pampa_Tablet` (API 35) come sostituto.
5. **Sempre sull'emulatore** (posti della regola sulla posizione e sulla tendina):
   - apertura del radar **col GPS** con una posizione finta (`adb -s <seriale-emulatore> emu geo fix <lon> <lat>`, per esempio
     Bologna `11.3426 44.4949`): nessun lampo sull'Italia prima di arrivare sul punto;
   - **testo della tile «Pioggia» con l'orario**, guardato nella tendina dell'emulatore;
   - i **widget**, se sul tablet il gruppo del debug non si distingue da quello dell'app vera (blocco B, punto 1).

## Blocco A · 45 minuti · cielo, radar, due pannelli, prestazioni, video

**Pre-check in sola lettura** (regole generali; comandi shell sul tablet con `adb -s <seriale-tablet> shell …`):
`adb devices`; `dumpsys package dev.pampa.fluidweather | grep -E 'versionName|firstInstallTime'` (solo per sapere che c'è);
`settings get system font_scale`; `settings get system accelerometer_rotation`; `settings get system user_rotation`;
`dumpsys battery | grep temperature`; `dumpsys thermalservice | grep -i 'status'`. Se il tablet è caldo, si aspetta.

`device_open`, poi:

1. **Installazione:** `adb -s <seriale-tablet> install -R app-debug.apk` (solo `.debug`). Avvio con `am start --user 0`. Al permesso di posizione
   **«Non consentire»**; prima di qualunque cattura si crea nel debug il posto di prova **«Bologna»** e lo si sceglie come
   posto attivo. Nessuna cattura con «La mia posizione».
2. **Cielo AGSL (priorità 1):** Home (su «Bologna») per 30 s. Log limitati al PID debug come nelle regole generali. Il cielo è vivo
   (nuvole che si muovono, luce del sole). Scrub della pagina oraria: il cielo cambia ora e torna ad «adesso» al rilascio.
   Dall'emulatore resta da guardare qui il vetro: `FluidGlass` non deve dire «rifiutato» (su SwiftShader due shader del
   vetro lo erano).
3. **Radar R37:**
   - due dita ruotate: la mappa **non** gira; pizzico: zoom; trascinamento: pan (il verso segue il dito);
   - pressione lunga col livello precipitazioni: la sonda si apre sul punto del dito, una vibrazione, nessun tocco dopo;
     con un livello OWM non succede niente;
   - apertura con il posto salvato del **debug** («Bologna»): nessun lampo sull'Italia. L'apertura col GPS **non** si fa sul
     tablet: è nei punti dell'emulatore (Preparazione, punto 5).
4. **Due pannelli:** rotazione in orizzontale (se serve, `accelerometer_rotation 0` + `user_rotation 1`, valori annotati):
   Home a sinistra e pagina a destra (≈ 512 + 768 dp). Con un foglio aperto in verticale, ruotare: il foglio diventa la
   pagina di destra; tornando in verticale nessun foglio si apre da solo. Split-screen **solo dell'app con sé stessa**
   (niente Impostazioni di sistema accanto): sopra e sotto i 1000 dp il layout cambia senza perdere la pagina.
5. **Prestazioni:** `dumpsys gfxinfo dev.pampa.fluidweather.debug reset`, 60 s di Home e 60 s di radar in riproduzione,
   poi `dumpsys gfxinfo dev.pampa.fluidweather.debug framestats`. Calore: Home ferma 10 minuti, poi `thermalservice` e
   `battery`.
6. **Video per il README** (solo l'app, barra di stato tagliata, tutti su «Bologna»): Home col cielo vivo (15 s), scrub
   dell'oraria (10 s), radar in riproduzione (15 s), due pannelli in orizzontale (10 s).

**Ripristino A:** rotazione ai valori annotati; app debug **disinstallata solo se propria** (`adb -s <seriale-tablet> uninstall dev.pampa.fluidweather.debug`)
**se il blocco B non parte subito dopo**, perché fra i blocchi può passare qualcun altro (lasciata installata solo se il «via»
del blocco B arriva insieme alla fine di A); `device_close`; rilettura di `font_scale`, `accelerometer_rotation`,
`user_rotation` e, se disinstallata, `dumpsys package dev.pampa.fluidweather.debug` (non c'è); «tablet libero».

## Blocco B · 45 minuti · widget e tile, accessibilità, Laboratorio

**Pre-check in sola lettura:** come in A, sempre con `adb -s <seriale-tablet> shell …`, più
`settings get secure enabled_accessibility_services`; `settings get secure accessibility_enabled`;
`settings get secure touch_exploration_enabled`; `cmd locale get-app-locales dev.pampa.fluidweather.debug`;
`settings get secure sysui_qs_tiles` (per rimettere la tendina com'era).

`device_open`, poi:

0. **Se il debug è stato disinstallato alla fine di A:** `adb -s <seriale-tablet> install -R app-debug.apk`, permesso di posizione **«Non
   consentire»**, di nuovo il posto di prova «Bologna» come posto attivo. Il valore di `cmd locale get-app-locales` del
   pre-check si legge dopo questa installazione.
1. **Widget e tile** (permesso di Alessio: **solo una pagina nuova vuota in fondo alla home**):
   - si aggiunge una pagina vuota **in fondo**, senza spostare pagine o icone. Se il launcher non lo permette senza spostare
     niente, il punto si fa sull'emulatore;
   - **il gruppo giusto nel selettore:** sul tablet c'è anche l'app vera, e le due app hanno la **stessa etichetta
     «FluidWeather»**, quindi i gruppi sono due. Si prende quello del **debug**, riconosciuto nell'albero di accessibilità
     (pacchetto o risorsa del gruppo). Se i due gruppi non si distinguono, i widget si fanno **sull'emulatore**;
   - **subito dopo ogni aggiunta, prima di qualunque cattura:** `adb -s <seriale-tablet> shell "dumpsys appwidget | grep -E 'dev\.pampa\.fluidweather'"`
     (filtrato dentro `adb shell`): nella sezione dei widget la nuova istanza deve avere il provider
     `dev.pampa.fluidweather.debug/…`. Se è un provider di `dev.pampa.fluidweather` (l'app vera), il widget si **toglie
     subito, senza catture**, e i widget passano sull'emulatore;
   - sulla pagina nuova: «Pioggia prossima ora» (4×2), «Barometro» (2×2), «Adesso» (1×1), «Pioggia sì/no» (2×1), in entrambi
     gli stili; anteprime nel selettore senza «Aggiunta del widget non riuscita»; tocchi (pioggia → Precipitazioni,
     barometro → Pressione);
   - **tile «Pioggia» senza mai aprire la tendina:** annotato `sysui_qs_tiles` (pre-check), poi
     `adb -s <seriale-tablet> shell cmd statusbar add-tile dev.pampa.fluidweather.debug/dev.pampa.fluidweather.feature.appwidget.RainQuickTileService`,
     `cmd statusbar click-tile <stesso componente>` (deve aprire la pagina del debug), `cmd statusbar remove-tile <stesso
     componente>`. Alla fine `sysui_qs_tiles` deve essere **identico** al pre-check; se non lo è, segnalare la discrepanza senza sovrascrivere altre tile. Il testo della tile con l'orario si guarda sull'emulatore;
   - **alla fine:** tolti i 4 widget e la pagina, tolta la tile (`sysui_qs_tiles` come nel pre-check). Nessuna cattura delle altre pagine del launcher.
2. **Accessibilità** (pochi minuti):
   - TalkBack acceso dai valori annotati; Home (su «Bologna»), radar («Mappa del radar», azione di pressione lunga), una
     scheda del Laboratorio; poi i tre valori rimessi **esatti** e controllo con `dumpsys accessibility`;
   - testo al 200% (`settings put system font_scale 2.0`): Home, pagina oraria, Impostazioni notifiche **del debug** (non
     quelle di sistema); poi `font_scale` al valore annotato;
   - RTL solo per l'app: `cmd locale set-app-locales dev.pampa.fluidweather.debug --locales ar`; Home e radar specchiati;
     poi di nuovo il valore annotato.
3. **Laboratorio:** nel debug, i quattro interruttori del gruppo «Per te»; le schede compaiono in fondo alla Home e si
   aprono a destra in orizzontale; spegnendone uno con la pagina aperta, la pagina si chiude.

**Ripristino B (finale):** solo dopo il controllo di proprietà della sessione, `adb -s <seriale-tablet> uninstall dev.pampa.fluidweather.debug`; `device_close`; rilettura di
`enabled_accessibility_services`, `accessibility_enabled`, `touch_exploration_enabled`, `font_scale`,
`sysui_qs_tiles`, rotazione; `dumpsys package dev.pampa.fluidweather.debug` deve dire che non c'è; l'app di Alessio
`dev.pampa.fluidweather` invariata (stesso `versionName`/`firstInstallTime` del pre-check); «tablet libero».

## Telefono · Blocco T · Galaxy S25 · 45 minuti · barometro, layout, widget e tile, accessibilità, prestazioni

Alessio lo presta perché **ha il barometro** (il Tab S9 no). È il suo **telefono personale** (contatti, notifiche, foto): tutte
le regole generali valgono, e in più:

- **Solo `dev.pampa.fluidweather.debug`**, lo stesso APK del tablet (verificare hash e `arm64-v8a`). Le app vere
  (`dev.pampa.fluidweather` se c'è, PampAI, le altre Pampa) non si aprono e non si toccano.
- **Onboarding:** posizione **«Non consentire»**, notifiche **«Più tardi»** (così il debug non scrive nella tendina di
  Alessio), «Installa PampAI» no. Poi il posto di prova **«Bologna»** come posto attivo, prima di qualunque cattura.
- **«Bologna» si scrive con `agent-device fill`** (testo impostato sul campo), mai con la tastiera di Alessio (PixelBoard
  impara le parole) e mai incollando.
- **Nelle Impostazioni del debug non si toccano** «Esenzione batteria», «Allarmi esatti» / modalità «Massimo», il bottone
  che apre le notifiche di **sistema**, «Installa PampAI», «Continua in PampAI»: aprono pagine di sistema o altre app.
- **Niente TalkBack sul telefono:** non cambiare i servizi di accessibilità già attivi. TalkBack si prova sul tablet (blocco B).
- **Pagina Pressione:** la quota usata per la riduzione deve venire dal posto o risultare «sconosciuta» (la posizione è
  negata). Se compare una quota «dal GPS», niente catture di quella pagina e il punto è KO.
- **Batteria:** non si collega né si stacca niente. Sotto il 20% o con lo stato termico sopra 1 si saltano
  prestazioni e calore.
- **Niente file lasciati sul telefono:** a fine blocco `/sdcard` ha lo stesso numero di voci del pre-check.
- **Launcher:** solo la pagina nuova vuota in fondo per i widget. Niente catture della pagina iniziale.

**Pre-check in sola lettura** (`adb -s <seriale-telefono> shell …`, valori annotati):
`adb devices`; `pm list packages dev.pampa.fluidweather` e, se c'è l'app vera,
`dumpsys package dev.pampa.fluidweather | grep -E 'versionName|firstInstallTime'`; `settings get system font_scale`;
`settings get system accelerometer_rotation`; `settings get system user_rotation`;
`settings get secure enabled_accessibility_services`; `settings get secure accessibility_enabled`;
`settings get secure sysui_qs_tiles`; `settings get global airplane_mode_on`;
`dumpsys battery | grep -E 'level|temperature'`; `dumpsys thermalservice | grep -i 'status'`;
`dumpsys sensorservice | grep -i -m3 pressure` (il barometro c'è); `ls /sdcard | wc -l`. Se il telefono è caldo, si aspetta.

`device_open`, poi:

1. **Installazione e onboarding:** `adb -s <seriale-telefono> install -R app-debug.apk`; avvio con
   `am start --user 0 -n dev.pampa.fluidweather.debug/dev.pampa.fluidweather.MainActivity`. L'onboarding su un telefono col
   barometro **non** deve dire «This device has no barometer». Posizione negata, notifiche più tardi, «Bologna» attivo.
   `cmd locale get-app-locales dev.pampa.fluidweather.debug` annotato.
2. **Barometro (priorità 1):**
   - «Motore e precisione» (`fluidweather://open/settings-engine`, aperto con `agent-device open <pkg> <url>`): con l'app
     davanti, «Last raw reading» si aggiorna (una lettura ogni 10 s) con un valore plausibile (≈ 900–1050 hPa);
   - **«Run the calibration»** col telefono **fermo sul tavolo** (circa 10 minuti in background, mentre si fanno i punti 3–4
     senza muoverlo troppo, oppure insieme al calore del punto 6): avanzamento «x of y», «Waiting for a still moment» se lo si
     muove; esito «Barometer calibrated» con bias e confidenza, oppure un messaggio onesto («No reference pressure for your location»,
     «Too much movement»). A posizione negata non si valida il bias: la pressione della città di prova non è un riferimento per il sensore;
   - **pagina Pressione** (`fluidweather://open/pressure`): su Bologna solo i provider. Per la serie del sensore,
     le soglie e la marea usare separatamente «La mia posizione» a permesso negato, senza catture o video,
     poi ripristinare Bologna. Se manca la serie accettare il messaggio di dati insufficienti;
   - log solo del PID debug come nelle regole generali, con i tag `SamplingScheduler`, `Calibration`, `Barometer`.
3. **Layout del telefono** (una colonna, ≈ 412 dp):
   - Home su «Bologna» per 30 s: cielo AGSL vivo, log `FluidShader|LiveSky|FluidGlass` senza «rifiutato»;
   - scorrimento fino in fondo: a fine corsa la barra flottante non copre testo (sull'emulatore copriva «PRECIPITATION»);
   - pagine Oraria, Precipitazioni, Pressione, Radar: apertura, chiusura col gesto indietro, niente testi tagliati. Da
     ricontrollare qui i difetti visti sull'emulatore: asse della pioggia con tre «0.00 in», colonna delle ore che va a capo,
     titolo «My location» al posto del nome del posto;
   - radar: pizzico, pan (il verso segue il dito), pressione lunga col livello precipitazioni (sonda e vibrazione);
   - orizzontale breve: `accelerometer_rotation 0` + `user_rotation 1` (valori annotati: 1 e 0), Home e un foglio senza
     tagli, poi rotazione rimessa **subito** ai valori annotati.
4. **Widget e tile:**
   - pagina nuova vuota **in fondo**, senza spostare niente (altrimenti emulatore). Se l'app vera non è installata c'è un
     solo gruppo «FluidWeather», ma il controllo `dumpsys appwidget` (provider `dev.pampa.fluidweather.debug/…`) si fa
     comunque **prima di ogni cattura**;
   - **«Barometro» (2×2) è il punto del telefono:** su Bologna non deve attribuire il sensore alla città. Il tocco apre Pressione. Poi «Pioggia
     prossima ora» (4×2), «Adesso» (1×1), «Pioggia sì/no» (2×1), in entrambi gli stili; anteprime senza «Aggiunta del widget
     non riuscita»;
   - tile come nel blocco B: `cmd statusbar add-tile`, `click-tile`, `remove-tile` sul componente
     `dev.pampa.fluidweather.debug/dev.pampa.fluidweather.feature.appwidget.RainQuickTileService`, **mai la tendina**;
     `sysui_qs_tiles` identico al pre-check;
   - **alla fine:** tolti i 4 widget e la pagina; il numero di pagine (puntini contati stando sulla pagina nuova) torna
     quello di prima. Nessuna cattura del resto del launcher.
5. **Accessibilità senza TalkBack:**
   - testo al 200% (`settings put system font_scale 2.0`): Home, Oraria, Pressione, Impostazioni del debug; poi
     `font_scale` al valore annotato (1.0);
   - RTL solo per l'app (`cmd locale set-app-locales dev.pampa.fluidweather.debug --locales ar`): Home, Pressione e radar
     specchiati; poi di nuovo il valore annotato.
6. **Prestazioni e calore** (solo con batteria ≥ 20% e stato termico ≤ 1):
   `dumpsys gfxinfo dev.pampa.fluidweather.debug reset`, 60 s di Home e 60 s di radar in riproduzione, poi `framestats`.
   Calore: Home ferma 10 minuti sul tavolo (vale anche come tempo fermo per la taratura), poi `thermalservice` e `battery`.
7. **Video per il README** (solo l'app, barra di stato tagliata, tutti su «Bologna»): Home col cielo vivo (10 s), pagina
   Pressione (10 s), radar in riproduzione (10 s). Se il tempo manca si salta prima questo punto, poi il 5.

**Ripristino T (finale):** rotazione ai valori annotati; `font_scale` al valore annotato; widget, pagina e tile tolti;
solo dopo il controllo di proprietà della sessione, `adb -s <seriale-telefono> uninstall dev.pampa.fluidweather.debug` (porta via anche taratura, allarmi e lingua dell'app);
`device_close`; rilettura di `font_scale`, `accelerometer_rotation`, `user_rotation`, `enabled_accessibility_services`
(stringa **identica**), `accessibility_enabled`, `sysui_qs_tiles`, `airplane_mode_on`, `ls /sdcard | wc -l`;
`dumpsys package dev.pampa.fluidweather.debug` deve dire che non c'è; l'app vera, se c'è, invariata; batteria e stato
termico annotati; nel thread `[Fluid engine v4]` «**telefono libero**» con l'ora.

## Fuori dal tablet

- **DeX:** solo emulatore, se c'è.
- **Schede di Aria e «Continua in PampAI»:** solo con una PampAI `dev.pampa.pampai.debug` (sul tablet, se fornita) o
  sull'emulatore; altrimenti restano da verificare con la release.
- **Errori di rete del radar** (nota sulle tessere, ripiego «Riprova»): solo emulatore, niente modalità aereo sul tablet.
- **Radar aperto col GPS:** solo emulatore, con una posizione finta (`emu geo fix`). Sul tablet il permesso di posizione
  del debug resta negato.
- **Testo della tile «Pioggia» con l'orario:** solo emulatore (sul tablet la tendina non si apre).
- **Widget:** sull'emulatore se sul tablet il gruppo del debug non si distingue da quello dell'app vera.

## Rapporto

Per ogni punto: esito (OK / KO / saltato e perché), catture e video ammessi, `framestats` e temperature, esiti dei log
e confronto pre/post (solo invariato o difforme). Il rapporto va all'orchestratore di FluidWeather; i KO diventano
pacchetti di correzione.
