# W4 e W5 · Fluid Weather su Wear OS

L’app `:wear` usa il posto GPS scelto dal telefono. Non chiede una posizione, non raccoglie la pressione e non scarica previsioni. L’installazione e gli aggiornamenti spettano al Pampa Store. In debug e staging i due APK hanno lo stesso identificativo con suffisso `.debug`. Il publisher legge `versionCode` e `versionName` in chiaro in `app/build.gradle`. Il polso legge la stessa configurazione e aggiunge 50 al codice del telefono. La configurazione della firma è condivisa in `gradle/pampa-signing.gradle`.

Per il contratto v1.1, ogni `assemble` di variante esegue il proprio `verify…WearApk` sul risultato del confezionamento. Deve esserci un solo APK di dimensione compresa tra 1 byte e 100 MiB inclusi. Senza librerie native l’elenco delle ABI è vuoto. Le ABI ammesse sono `armeabi-v7a`, `arm64-v8a`, `x86` e `x86_64`, con almeno una a 64 bit. Release e staging contengono solo le due ABI ARM. Staging eredita anche le ottimizzazioni e la riduzione delle risorse della release, disabilita il debug e usa la firma debug della VM. Il controllo verifica l’allineamento a 16 KiB sia dei segmenti ELF delle librerie native sia del pacchetto con `zipalign`. I test sui due manifest uniti verificano che i tre marcatori Wear siano esclusivi dell’APK per il polso.

## Dati e ritiro

Il telefono trova la capability `fluidweather_wear` anche con le risorse ridotte della release. Su R38 i servizi dell’orologio hanno filtri separati.

- `WeatherListener` accetta solo il percorso esatto `/fluidweather/watch/v1/meteo`. La stringa `payload` viene decodificata con il codec di `:wear-contract`. L’ultima versione leggibile resta in `noBackupFilesDir/meteo-v1.json`, scritta con `AtomicFile`. Un messaggio più vecchio, danneggiato o di versione futura non sostituisce una copia buona.
- `WatchBridge` riceve soltanto le ricevute sotto `/fluid-wear/receipt/`. `WatchDataLayer` estrae i byte e li passa a `FluidWearSync.route` con il ruolo `Watch`. Per l’invio si usa `FluidWearDataLayer.flush()`.

Ogni lettura e cancellazione sul polso passa da `WatchDataLayer` con l’host `*` documentato per [DataClient](https://developers.google.com/android/reference/com/google/android/gms/wearable/DataClient) e `FILTER_LITERAL`. Al ricevimento di una conferma valida o alla scadenza, si cancellano soltanto `wear://*/fluid-wear/event/<id>` e `wear://*/fluid-wear/receipt/<id>`. L’helper R38 crea URI privi di host anche nella pulizia automatica. Con FW-24 in R39 si potrà tornare a `FluidWearListenerService` e a `FluidWearDataLayer.forget()` dopo aver verificato gli stessi percorsi nei test.

Alla riapertura, `RefreshController.resume()` ritenta la pulizia delle coppie già chiuse che erano state inviate. La pulizia avviene in parallelo alla ripresa della richiesta corrente. `WatchDataLayer` ricorda nel processo gli identificativi già puliti fino al limite dell’outbox. Un errore resta ritentabile e una nuova ricevuta riapre la pulizia del relativo identificativo.

Al lancio, il polso legge `wear://*/fluidweather/watch/v1/meteo` e aggiorna `WeatherStore`. Un ritiro o una lettura riuscita senza l’elemento svuota file e schermata. Una lettura fallita lascia la copia. Una risposta partita prima di una notifica non può annullarla. Per il passaggio a FW-19 occorrerà anche ritirare il percorso R38 dal telefono.

Le scadenze della testata e del controllo delle allerte sono quelle di `weather.complications(nowMillis)`. In assenza di un fix il contratto non porta un fuso orario e l’ora del dato segue l’orologio. In presenza del posto si usa il suo fuso. Quando manca del tutto l’istantanea si usa la lingua del polso finché il telefono non invia la propria. Il formato a 12 o 24 ore segue la lingua e il Paese del payload. Come nella Home, la prima ora può essere iniziata da al massimo 30 minuti. Il testo CAP resta nella lingua dell’ente. In ambient l’ora del polso e il riepilogo dell’eventuale allerta attiva si aggiornano con il tick di Wear OS.

## Aggiornamento

La ghiera scorre soltanto. Per chiedere il giro GPS, tirare con il dito dalla cima. La soglia è `FluidWearDimens.DiscMedium`. L’arco segue il gesto e il feedback aptico scatta al rilascio. Con TalkBack l’azione «Aggiorna» è disponibile anche su «Adesso» e sul messaggio di stato vuoto.

`RefreshController` accoda `aggiorna` vuoto e chiama `flush()`. Finché resta in coda, tre segmenti fissi segnalano l’attesa anche dopo la scomparsa dell’avviso. Un nuovo gesto mostra «Aggiornamento già in corso». La ricevuta «Registrato» lascia la richiesta in attesa di un’istantanea con ora di generazione più recente. Una risposta senza meteo conclude l’attesa e lascia il solo avviso in pagina. Il rifiuto o la scadenza dopo 60 secondi producono «Non riuscito». Dopo una riapertura un evento ancora valido conserva la scadenza originaria. In R39 si potrà sostituire `R38RefreshList` con l’implementazione FW-22 senza toccare la pagina o il controller.

## Complicazioni sul quadrante

Le tre sorgenti di `WeatherComplications.kt` leggono la stessa copia di W4. Quando cambia il dato o viene
ritirato, `WeatherStore` chiede il ridisegno. L’intervallo periodico è zero. Un tocco su ciascuno spazio apre `WatchActivity` anche in assenza del dato.

Sul Watch 7 in always-on il quadrante Sporty Classic può lasciare visibile una voce scaduta.
Il polso programma un allarme per il primo inizio o termine futuro delle sorgenti attive.
Conserva lo stato di ogni spazio per sorgente e identificativo. Una richiesta può far conoscere
uno spazio già configurato prima di un aggiornamento. Dopo la rimozione, possono riaprirlo soltanto
un’attivazione esplicita o l’elenco del sistema letto dopo quella rimozione. Alla rimozione dell’ultimo spazio, al ritiro dei dati o quando finiscono
le voci future, il polso annulla l’allarme.

A ogni scatto, riavvio, aggiornamento dell’app, cambio di ora o fuso, `ComplicationReceiver` rilegge
lo stato e programma il prossimo confine. Fino a SDK 35 usa le richieste AndroidX con `FluidWearSurfaces.refresh`. Da SDK 36
AndroidX avvia l’invio in una coroutine separata e senza protezione: se il gestore di sistema rifiuta, cade
l’app. Ogni ridisegno, anche all’arrivo di un dato, usa quindi direttamente
[`ComplicationsManager`](https://developer.android.com/reference/com/google/wear/services/complications/ComplicationsManager)
per leggere gli spazi attivi e inviare a ciascuno la stessa sequenza di testi, icone e intervalli.
Il ricevitore attende le risposte per un massimo complessivo di otto secondi, ma una risposta più tarda
ridisegna ancora. La conferma indica che il sistema ha elaborato la richiesta. L’ora del disegno effettivo
si verifica sul quadrante.

Prima di ogni ridisegno è già armata una riprova dopo un minuto, che si annulla quando tutti gli spazi hanno
risposto. Copre il rifiuto, il silenzio e il processo fermato a metà. Le riprove seguono dopo 1, 2, 4 e 8 minuti,
poi ogni quarto d’ora. Un nuovo confine o un nuovo dato ricomincia da un minuto e sostituisce il ridisegno ancora
in attesa. Senza nostre complicazioni sul quadrante non si arma nulla. Uno spazio scoperto solo leggendo l’elenco
del sistema riceve la riprova in quel momento, prima dell’invio.

L’allarme è esatto (`setExactAndAllowWhileIdle`, `RTC_WAKEUP`) e può risvegliare il polso in Doze. Uno
approssimato può slittare di un’ora, troppo per un «Nessuna» scaduto. Usa `USE_EXACT_ALARM`, concesso
all’installazione senza chiedere nulla. Google Play lo riserva a sveglie e calendari: se un giorno l’app
andasse anche lì, la scelta va rivista. Senza il permesso resta l’allarme approssimato. Con il telefono
vicino ogni dato nuovo sposta l’allarme in avanti, quindi scatta soprattutto a telefono lontano. Il ricevitore
usa solo dati locali, senza rete o timer periodici. Il quadrante decide quando disegnare. Per «Nessuna» TalkBack legge anche il termine
dell’intervallo visibile, nel fuso del posto e nel formato orario della lingua del telefono.

| Chiave | Formati | Dato |
|---|---|---|
| `meteo-adesso` | `SHORT_TEXT` | Numero nell’unità del telefono con il solo grado e icona giorno/notte. TalkBack legge la condizione e la temperatura con °C o °F. |
| `meteo-pioggia` | `RANGED_VALUE`, `SHORT_TEXT` | Massimo delle tre finestre da 0 a 100, con rampa dell’accento Fluid. Zero valido mostra «0%». Se manca il verdetto l’anello mostra una nuvola barrata, anche quando il quadrante nasconde il testo. |
| `meteo-allerta` | `SHORT_TEXT` | Il triangolo pieno identifica un avviso in vigore, con due punti esclamativi per grave ed estrema. Il triangolo vuoto accompagna «Nessuna» o «—» (dato non disponibile). Il triangolo barrato distingue «Spente» e «—» per zona non coperta. |

L’editor usa esempi fissi nella lingua dell’orologio. I dati reali
seguono la lingua del telefono. Il testo breve dell’allerta indica il pericolo in sette caratteri al massimo.
Ad esempio «Yellow High-temperature Warning» diventa «Caldo» o «Heat» e «Flash Flood Warning» diventa
«Piena» o «Flood». Se il nome non è riconosciuto, si mostra la gravità. Se manca anche la gravità si legge
«Allerta» o «Alert». TalkBack conserva il testo originale del campo CAP e specifica la gravità.

La [timeline AndroidX](https://developer.android.com/reference/androidx/wear/watchface/complications/datasource/ComplicationDataTimeline)
contiene solo intervalli limitati. A ogni richiesta l’orologio calcola le voci con
`weather.complications(at)`, scarta gli intervalli trascorsi e taglia quello corrente all’istante
della richiesta. Se la prima voce è futura, una voce esplicita «—» copre il tratto iniziale.
Così anche il passaggio da «—» all’inizio di un avviso produce dati diversi dopo la serializzazione.
Il quadrante può scartare gli aggiornamenti uguali al precedente. Se l’ora torna indietro,
`TIME_SET` ricostruisce le voci a partire dal nuovo istante. La temperatura parte dal download e dura fino alla prima scadenza fra testata e previsione.
La prima ora successiva alla generazione con fase giorno/notte diversa cambia la sola icona. Il nowcast
dura un’ora dal verdetto. Le allerte partono dal più recente fra controllo e generazione del messaggio e
cambiano a ogni inizio o fine CAP entro la scadenza del feed. Se l’elenco ha raggiunto il limite di cinque
avvisi, nei periodi senza avvisi noti in vigore si vede «—». Un sesto avviso potrebbe essere rimasto sul
telefono. Gli avvisi futuri restano consultabili nell’elenco e compaiono sul quadrante all’inizio utile.

In ambient il quadrante può ridisegnarsi una sola volta al minuto. Il termine di ogni voce si arrotonda
al minuto per difetto e l’inizio di una voce futura al minuto per eccesso. Il minuto incerto fra due stati
mostra «—». La precisione nel contratto resta in millisecondi. Il quadrante sceglie la voce al prossimo
disegno. Se legge solo il valore predefinito mostra «—» oppure lo stato stabile delle allerte disattivate
o della zona non coperta. In W6 verificare il supporto alla timeline e la latenza effettiva in ambient.
Per adottare FW-20 in R39 si potrà sostituire la
conversione in `ComplicationData` mantenendo le scadenze del contratto.

## Prove

`:wear:testDebugUnitTest` verifica il manifest unito e genera gli scatti PNG in `wear/build/w4/`. Le prove usano un orologio rotondo da 192 o 225 dp a densità doppia, una previsione di prova a Forlì e un avviso sintetico. Le icone sono vettori Android. Per W5 lo stesso task produce `wear/build/w5/complicazioni.png`. Il disegno di prova usa testo, immagini e rampa dei veri `ComplicationData` con il nome dell’evento del feed italiano salvato e nomi di avvisi NWS. Il renderer rimpicciolisce il testo per farlo entrare. La leggibilità negli spazi stretti va verificata in W6 sul quadrante scelto.

Sul Galaxy Watch 7 con S25, in W6, verificare quanto segue insieme alle prove di [TELEFONO.md](TELEFONO.md).

- Consegna a processo chiuso, primo avvio, perdita della posizione, scadenze, cambio lingua e unità, ritorno dalla disconnessione e cancellazione anche dopo riavvio.
- Ritiro e pulizia delle ricevute su Play services reale. Verificare che dopo ciascun aggiornamento spariscano solo l’evento e la relativa ricevuta, con il meteo ancora presente. Dopo «Cancella tutti i dati» deve sparire anche il meteo.
- Scorrimento, sensibilità della ghiera, aptica, azione TalkBack, caratteri grandi, gesto breve e inversione. Controllare i tre esiti del giro e la ricezione di avvisi lunghi.
- Entrata e uscita dalla modalità ambient, aggiornamento al minuto, protezione del pannello, riduzione delle animazioni e consumi a schermo spento.
