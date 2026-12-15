# Piano · Fluid Weather sull'orologio (Galaxy Watch 7)

**Data:** 2026-12-15 · **Branch:** `t3/fluid-engine-r35-migration` @ `15d3c87` · **Engine:** R37 `c88891c6`
**Stato:** approvato da Alessio il 2026-12-15 con le decisioni D-W1..D-W4 (sezione 7).

---

## 1. La richiesta (thread `[Fluid engine v4]`, 15/12)

1. **Installazione, aggiornamenti e collegamento li fa il Pampa Store.** Niente codice di consegna né di
   aggiornamento. Sul telefono il tasto «Installa/Aggiorna sull'orologio» apre lo Store (link diretto e schema
   del manifest per l'orologio arrivano dall'engine).
2. **L'orologio mostra quello che mostra il telefono, con i dati presi tutti dal telefono:** tempo attuale,
   prossime ore, nowcast, prossimi giorni, temperatura percepita, allerte meteo.
3. **Il barometro dell'orologio non si usa.** La pressione la raccoglie solo il telefono.
4. **Sul quadrante: la complicazione, non la Tile a tutta pagina** (confermato, D-W1).
5. **Prima si corregge un difetto del telefono:** le allerte meteo non funzionano (PampAI riceve un errore).

## 2. Cosa c'è oggi (audit)

**Il telefono ha già tutti i dati.**
- `WeatherSnapshot` (`core-weather`): previsione fusa per ore e giorni, la percepita si calcola dalle ore fuse
  (stessa formula di `ActivityWindows`). Il ciclo in background la salva per ogni posto.
- `NowcastSnapshot` (`core-weather`): verdetto del barometro del telefono e osservazione della pioggia.
- `OfficialAlertsClient` (`core-weather`): Meteoalarm (Europa) e NWS (USA) con risolutore CAP 1.2.
- Lo stesso giro alimenta già i widget Glance (`AppWidgetRefreshBus`, `installAppWidgetUpdates`): è il punto
  d'aggancio naturale per l'invio all'orologio.

**Nel repo non c'è niente per l'orologio.** `engine-wear` ed `engine-wear-sync` sono opt-in e non sono in
`engine.properties` né nel blocco engine di `settings.gradle`.

**Cosa dà l'engine R37** (`engine/skill/fluid-engine/references/moduli/wear.md`, `wear-sync.md`):
- `engine-wear`: `FluidWearTheme`, `FluidWearList` con gli stati (carica, vuoto, errore, dati vecchi),
  `FluidWearListRow`, `FluidEdgeProgressRing`, ghiera, always-on, Tile e complicazioni nello stile Fluid
  (`FluidStatusComplicationService(key)`: testo breve fino a 7 caratteri, testo lungo, intervallo; **niente icone**).
- `engine-wear-sync`: lo stato del telefono mostrato ad app chiusa (`FluidWearStatus`: chiave, titolo, valore,
  riga sotto, avanzamento, scadenza), l'evento del polso con la ricevuta, l'archivio su file letto da Tile e
  complicazioni. **Basta per le complicazioni, non per le schermate**: ore, giorni e allerte sono elenchi, e lo
  stato non ha un campo per un contenuto ricco (richiesta FW-19).
- Il Data Layer di Wear OS passa da `play-services-wearable` 20.0.1, che l'app aggiunge da sé in tutti e due i
  moduli (gratuito ma non open source: l'engine lo permette col permesso GPL-3.0 § 7).
- **Non provato dall'engine:** il Data Layer vero fra telefono e orologio. Lo proveremo noi (W6).

**Vincolo del Data Layer:** telefono e orologio devono avere **lo stesso `applicationId`**
(`dev.pampa.fluidweather`) e **la stessa firma** (`pampa.jks`). Il Pampa Store installa quindi due APK firmati
con la stessa chiave: uno per il telefono, uno per l'orologio.

**Allerte (W0, causa trovata il 15/12):** `feeds.meteoalarm.org` risponde 406 all'`Accept: application/json` che
`EngineHttp.get` mette di serie; la richiesta del feed ora manda `Accept: */*`. Resta da gestire per l'orologio un caso
diverso: se il Geocoder non dà il paese, oggi il client torna una lista vuota, cioè «nessuna allerta». In W2 il
compositore distingue **allerte non disponibili** da **nessuna allerta** (la complicazione dice «—», non «Nessuna allerta»).

## 3. Architettura proposta

```
TELEFONO (unico fornitore)                                    OROLOGIO (nessuna rete propria, nessun sensore)
giro meteo · nowcast · allerte · unità · posto scelto
        │
        ▼
WatchWeatherComposer ──► stati per le complicazioni ─┐
        │                (meteo-adesso, meteo-pioggia, │      archivio su file dell'engine
        │                 meteo-allerta)               ├─ Data Layer (urgente, ──► (letto ad app chiusa)
        └──────────────► istantanea ricca v1 ─────────┘   deduplicato)            │
                         (≤ 16 KiB, senza coordinate)                              ├─► app Compose per Wear
                                                                                   └─► complicazioni
evento «aggiorna» ◄──────────────────────────── ricevuta ◄──────────────── tira per aggiornare (TTL 60 s)
```

**Moduli nuovi**
- `:wear-contract` (Kotlin/JVM puro, zero Android): il modello `WatchWeather` v1, codifica e decodifica
  versionate (un campo sconosciuto si salta, una versione futura si rifiuta senza crash), tetti di dimensione.
  Lo usano tutti e due i lati, si prova sul computer.
- `:wear` (app Wear OS): `applicationId` `dev.pampa.fluidweather`, `minSdk 33` e `targetSdk 36` (contratto Store v1: `minSdk` ≥ 33, `targetSdk` ≥ 35), dipende solo da
  `engine-wear`, `engine-wear-sync`, `:wear-contract` e `play-services-wearable`. **Nessun** `core-sensor`,
  nessun permesso di sensori o posizione, nessuna rete.
- Lato telefono, in `:app` (pacchetto `wear`): il compositore, il pubblicatore, il servizio che riceve
  l'evento «aggiorna», la riga «Orologio» nelle Impostazioni.

**Cosa viaggia (istantanea v1):** un posto solo, **la posizione GPS del telefono** (D-W3: l'istantanea `gps` che il ciclo in background tiene già, la stessa del barometro e del widget); il nome della località (mai le coordinate), unità del telefono, ora di generazione
e di scadenza; *adesso* (temperatura, percepita, condizione giorno/notte, minima e massima, vento, umidità);
*prossime 12 ore* (ora, condizione, temperatura, probabilità di pioggia); *nowcast* (probabilità di pioggia a
1/2/3 ore, inizio o fine previsti, fonte: barometro o osservazione); *prossimi 7 giorni*; *allerte attive* (al
massimo 5: evento, gravità, inizio, fine, area, fonte, testo così com'è, accorciato).

**Privacy e cancellazioni:** «Cancella tutti i dati», cancellazione remota e cambio account **ritirano** anche
gli stati dell'orologio (`withdraw`). La pagina «Dati e privacy» lo dichiara. Niente backup lato orologio
(l'engine tiene l'archivio in `noBackupFilesDir`).

**Batteria:** si pubblica solo quando il contenuto cambia (impronta del contenuto) e al massimo una volta ogni
15 minuti, tranne le allerte nuove o ritirate e il cambio di posto, che partono subito.

## 4. Le fasi

| Fase | Cosa | Uscita | Autore | Review |
|---|---|---|---|---|
| **W0** | **Allerte sul telefono.** Causa vera (analisi in corso), test rosso→verde, correzione; verifica anche del banner in Home e della scheda `weather/alert` per PampAI. Se serve una prova sul telefono: log `adb logcat` sull'S25 (finestra dall'engine). | PampAI riceve allerte o «nessuna allerta attiva», mai un errore; test verdi su tutti i moduli | GPT-6.3 Astra (xhigh) | Claude Opus 5.5 + Gemini 4 Neon |
| **W1** | **Contratto dati.** `:wear-contract` con `WatchWeather` v1, codifica, tetti, andata e ritorno, campi sconosciuti, versione futura. `WatchWeatherComposer` sul telefono (da istantanea, nowcast, allerte, unità) con test. Invio di FW-19/FW-20 all'engine. | Test JVM verdi; dimensione misurata nei casi peggiori (≤ 16 KiB) | GPT-6.3 Astra (high) | Claude Opus 5.5 |
| **W2** | **Telefono: pubblicazione.** `engine-wear-sync` + `play-services-wearable` in `:app`; pubblicatore agganciato ai trigger dei widget (giro, passo del barometro, allerte, unità, posto); deduplica e tetto; ritiro su cancellazioni; servizio Phone per «aggiorna»; riga «Orologio» nelle Impostazioni (installata o no via `CapabilityClient`, tasto che apre lo Store con `pampastore://watch/dev.pampa.fluidweather` e `setPackage("com.pampa.store")`, `.debug` con lo Store `.debug`; senza Store la pagina di download, con uno Store vecchio la sua Home. **Nascosto** dietro un interruttore fino alla release di passaggio dello Store). | Test unitari e Robolectric; nessun cambiamento visibile se non c'è un orologio | GPT-6.3 Astra (xhigh) | Claude Opus 5.5 + Gemini 4 Neon |
| **W3** | **Adozione engine R38** `2f13ea06` (rilascio 4.0, consiglio dell'engine del 15/12) **prima di W4**: i pacchetti FluidWeather (FW-15 punti 4–6, FW-16 (1)(3), FW-17, FW-18) e i BREAKING dichiarati (enum `ProviderId`/`ModelKind`, `[[…]]` P-60). La **R39** (FW-19, FW-20 e le novità per l'orologio del pacchetto R39-V) si adotta dopo, leggera: solo API aggiunte. | Regressione completa verde sui 18 moduli | GPT-6.3 Astra (high) | Claude Opus 5.5 |
| **W4** | **App orologio** `:wear`: schermate *Adesso* (con percepita e allerta in evidenza), *Prossime ore*, *Nowcast*, *Prossimi giorni*, *Allerte*; stati vuoto («Apri Fluid Weather sul telefono»), vecchio («Non aggiornato alle 14:20»), in attesa; tira per aggiornare in cima all'elenco con ricevuta (D-W5); always-on, ghiera, TalkBack, testo grande, IT/EN; scatti di prova a 192 e 225 dp. **Conforme al contratto Store v1** (sezione 8): APK unico senza split, `uses-feature android.hardware.type.watch`, `meta-data com.pampa.store.WEAR_APK=true`, nessun `REQUEST_INSTALL_PACKAGES` (tolto con `tools:node="remove"` se arriva da una dipendenza), nessun codice di consegna o aggiornamento, `versionCode` dell'orologio = telefono + 50; un test sul manifest unito lo controlla. | `:wear:assembleDebug` e test verdi; scatti rivisti | GPT-6.3 Astra (xhigh) | Claude Opus 5.5 + Gemini 4 Neon |
| **W5** | **Complicazioni** (nessuna Tile, D-W1): *temperatura con icona* (testo breve), *pioggia nelle prossime ore* (intervallo 0–100%), *allerta attiva* (gravità ed evento, «Nessuna allerta» se non c'è); `FluidStatusComplicationService` per chiave, `FluidWearListenerService` Watch che chiede il ridisegno, tocco che apre l'app, anteprima, «—» con dato vecchio. | Test Robolectric sui dati delle complicazioni | GPT-6.3 Astra (high) | Claude Opus 5.5 |
| **W6** | **Prove sul Galaxy Watch 7 + S25** (finestra dall'engine, operatore Claude primario sul PC): installazione tramite Store, dati che arrivano ad app chiusa, complicazione sul quadrante, Bluetooth spento e riacceso, telefono riavviato, cambio unità e posto, allerta presente, «Cancella tutti i dati» che svuota il polso, consumo. Solo lettura sul resto, nessuna pubblicazione. | Esiti scritti in `docs/orologio/ESITI.md`, video se utili | Claude primario (operatore, installa APK compilati sulla VM) | — |

**Ordine:** W0 e W1 subito (W1 è Kotlin puro, indipendente dall'engine). W3 (R38) appena W0 è chiuso, poi W2 →
W4 → W5 → W6 su R38. Finché la R39 non esce, FW-19 e FW-20 hanno una **versione minima nell'app** (un elemento
del Data Layer suo per il contenuto ricco, una sorgente di complicazioni sua con l'icona), da sostituire con le API
dell'engine all'adozione della R39.

## 5. Richieste all'engine

**Stato al 15/12:** FW-19 e FW-20 **accettate per la R39** (pacchetto R39-V «orologio», con CV-06…CV-12 di
ClasseViva). La riconciliazione di CV-06 toglie gli stati spariti dal Data Layer ma non porta contenuto ricco. Nessuna
data per la R39.

**R39-V consegnato (15/12, commit engine `06541668`, non ancora nell'hash della R39 unita e rivista):** FW-19 = campo
`payload: String?` in coda a `FluidWearStatus` (testo UTF-8 fino a 64 KiB, `FWS` compatibile; Tile e quadrante leggono
ancora il riepilogo); FW-20 = icone monocromatiche su testo breve e intervallo, con i tipi immagine; FW-22 = tirare per
aggiornare in `FluidWearList` (dito, ghiera, azione TalkBack). **Conseguenza per W2:** il JSON del codec v1 va così com'è
nel `payload` di uno stato (chiave `meteo-dati`); finché siamo su R38 la stessa stringa viaggia su un elemento del Data
Layer dell'app, dietro un'interfaccia di trasporto che all'adozione della R39 passa allo stato senza cambiare il formato.
**Per W6:** sull'orologio vero vanno guardate la sensibilità della ghiera nel tirare per aggiornare, la vibrazione e le
icone delle complicazioni.

- **FW-19 · Contenuto ricco nello stato del ponte.** `FluidWearStatus` porta solo titolo, valore, riga sotto e
  avanzamento: un'app come Fluid Weather deve mandare al polso elenchi (ore, giorni, allerte). Chiediamo un campo
  opzionale `payload` (byte o testo UTF-8, versionato dall'app, fino a 64 KiB come gli eventi) negli stati, con le
  stesse regole di oggi (ultimo per chiave, scarto dei più vecchi, archivio su file letto ad app chiusa, ritiro con
  `withdraw`). In alternativa, un genere «documento» accanto a stato ed evento. Se la «riconciliazione dei dati» della
  R39 copre già questo, ci basta saperlo.
- **FW-20 · Icona nelle complicazioni** (confermata da D-W2). Testo breve e intervallo con un'immagine monocromatica
  (`MONOCHROMATIC_IMAGE`) e i tipi `SMALL_IMAGE`/`MONOCHROMATIC_IMAGE` in `FluidComplications`, con l'icona scelta
  dall'app per chiave (la condizione meteo). Il quadrante la tinge da sé.
- **FW-22 · Tirare per aggiornare in `FluidWearList`.** Gesto dalla cima dell'elenco (dito e corona/ghiera oltre
  l'inizio), indicatore sul bordo tondo, callback `onRefresh` e stato «in corso»/«fatto», movimento ridotto rispettato,
  TalkBack con un'azione equivalente. Fino ad allora versione minima nell'app.
- **Dallo Store (già annunciato dall'engine):** link diretto e schema del manifest per l'APK dell'orologio.

## 6. Rischi

- **Data Layer mai provato su dispositivi veri** (lo dice l'engine): lo scopriremo in W6; il piano lo mette alla
  fine apposta, con prove a Bluetooth spento e dopo un riavvio.
- **Stessa firma su due APK:** confermato dall'engine (15/12): stesso `applicationId` e stessa chiave `pampa.jks`;
  la firma la fa **la nostra build di release**, lo Store installa e aggiorna l'APK che pubblichiamo.
- **Complicazione corta:** 7 caratteri al massimo («-12°» ci sta, «-12 °C» no): si scrive il numero col solo grado.
- **Allerte con testo di terzi:** sul polso si mostrano così come sono, accorciate e con la fonte in chiaro.

## 7. Decisioni di Alessio (2026-12-15)

- [x] **D-W1 · Quadrante:** solo la complicazione. Nessuna Tile.
- [x] **D-W2 · Complicazioni:** *temperatura con icona* (serve FW-20), *pioggia nelle prossime ore* (anello con la
  probabilità), *allerta attiva*. Niente riga lunga.
- [x] **D-W3 · Posto:** sempre la **posizione GPS** del telefono, qualunque località si guardi sul telefono. Senza una
  posizione recente l'orologio dice «Posizione non disponibile» con l'ora dell'ultimo dato; non mostra un'altra località.
- [x] **D-W4 · Struttura:** un solo elenco scorrevole con la ghiera (`FluidWearList`): Adesso in alto, poi pioggia
  (nowcast), prossime ore, prossimi giorni, allerte.

- [x] **D-W5 · Aggiornare dal polso:** tirando giù l'elenco dalla cima, non con un tasto (Alessio, 15/12). Le altre
  scelte qui sotto le ha approvate.

Scelte approvate da Alessio il 15/12:
- le **notifiche** delle allerte arrivano già al polso dal telefono (le inoltra Android): nessuna notifica in più
  dall'app dell'orologio;
- **unità e lingua** seguono il telefono;
- **tira per aggiornare** in cima all'elenco (D-W5, al posto del tasto Aggiorna): chiede un giro al telefono, con
  «In coda» → «Aggiornato» (componente chiesto all'engine come FW-22, intanto versione minima nell'app);
- nessun dato meteo scaricato dall'orologio, nemmeno senza telefono: mostra l'ultimo arrivato con l'ora.

## 8. Contratto orologio v1 del Pampa Store (15/12, dall'engine)

Vale per ClasseViva Expressive, Fluidify, FluidWeather e PampAI; stabile salvo la prova O1 sul Galaxy Watch 7 (Wear OS
6 / Android 16 secondo Samsung, da leggere sull'esemplare). Piano dello Store: `/home/builder/pampa-store-orologio/PIANO-OROLOGIO.md`.

- **Link:** `pampastore://watch/${BuildConfig.APPLICATION_ID}` con `Intent.ACTION_VIEW` e `setPackage` = `com.pampa.store`
  in release, `com.pampa.store.debug` in debug (es. `pampastore://watch/dev.pampa.fluidweather.debug` → Store `.debug`, che
  riconduce `.debug` alla voce senza suffisso e lavora solo con dati di prova). `ActivityNotFoundException` →
  `https://github.com/Casual76/Pampa-store/releases/latest` con `ACTION_VIEW` **senza** `setPackage` (ultima stabile).
  Uno Store vecchio apre la sua Home. (Risposte dello Store del 15/12.)
- **L'APK dell'orologio deve:** avere stesso `applicationId` e stessa chiave del telefono (`.debug` con lo Store
  `.debug`); essere un APK unico, senza split, librerie native anche a 64 bit e allineate a 16 KB; dichiarare
  `<uses-feature android:name="android.hardware.type.watch"/>`; avere
  `<meta-data android:name="com.pampa.store.WEAR_APK" android:value="true"/>` in `<application>`; `targetSdk` ≥ 35,
  `minSdk` ≥ 33; `versionCode` sempre crescente fra le build per orologio (lo Store lo confronta solo con altre build
  per orologio: stesso numero del telefono o «+50» vanno bene; l'APK per orologio lo riconosce da `uses-feature` e
  `WEAR_APK`).
- **Non deve:** contenere codice di consegna o aggiornamento (worker, ricevitori, ADB); dichiarare
  `REQUEST_INSTALL_PACKAGES`; chiedere o rinunciare alla proprietà degli aggiornamenti. La capability Data Layer
  `pampa_store_wear` è dello Store.
- **Manifest:** la sezione `app.wear` del `manifest.json` del telefono la scrive il publisher leggendo l'APK firmato
  (mai a mano); l'APK dell'orologio va come asset della stessa release GitHub.
- **Lo Store sull'orologio (decisioni di Alessio):** gestione e catalogo anche dal polso; senza telefono, dopo 7 giorni
  aggiorna da solo le app installate (se l'opzione è attiva, in carica e su Wi-Fi senza costi); un invio interrotto
  riparte da zero; le app già installate passano allo Store al primo aggiornamento, con conferma sul polso e dati intatti.
- **Build di prova (precisazione dello Store e dell'engine, 15/12):** lo Store `.debug` riconosce i suffissi `.debug`,
  `.dev`, `.e4` e li riconduce alla voce senza suffisso; lo Store release non accetta mai pacchetti con suffisso. Le build
  di prova di telefono e orologio si compilano **tutte e due sulla VM** (sul PC non si usa Gradle) e quindi escono con la
  stessa chiave debug della VM, SHA-256 `f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe` (verificata
  con `apksigner` su `app-debug.apk`, mandata al thread dello Store il 15/12). Poi gli APK si scaricano sul PC, si
  verificano (byte, SHA-256, firma) e si installano nella finestra.
- **Precisazioni v1.1 (15/12, schema invariato):** APK dell'orologio da 1 byte a 100 MiB dopo la firma; `abis` vuoto
  senza librerie native, altrimenti solo `armeabi-v7a`/`arm64-v8a`/`x86`/`x86_64` con almeno una a 64 bit; **sempre due
  APK distinti**: l'APK del telefono non deve avere **nessuno** dei tre segni dell'orologio (`uses-feature
  android.hardware.type.watch` anche con `required="false"`, `com.pampa.store.WEAR_APK`,
  `com.google.android.wearable.standalone`); repository fisso `Casual76/FluidWeather`, download solo HTTPS da GitHub;
  in release vale solo l'impronta `pampa.jks` scritta nello Store; lo Store di prova installa sull'orologio solo le
  varianti `.debug`/`.dev`/`.e4` dal suo catalogo locale, firmate con le impronte di prova ricevute.
- **Passaggio:** **FluidWeather non pubblica build per orologio** fino alla release di passaggio coordinata dopo la
  prova della migrazione dello Store. Le build di prova si installano dal PC nelle finestre sui dispositivi (W6).
