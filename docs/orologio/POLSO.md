# W4 · Fluid Weather su Wear OS

L’app `:wear` usa il posto GPS scelto dal telefono. Non chiede una posizione, non raccoglie la pressione e non scarica previsioni. L’installazione e gli aggiornamenti spettano al Pampa Store. In debug i due APK hanno lo stesso identificativo con suffisso `.debug`. La versione si cambia in `versions-app.gradle`. Il codice del polso è quello del telefono più 50. La configurazione della firma è condivisa in `gradle/pampa-signing.gradle`.

Per il contratto v1.1, `assembleDebug` e `assembleRelease` eseguono `verifyDebugWearApk` e `verifyReleaseWearApk` sul risultato del confezionamento. Deve esserci un solo APK di dimensione compresa tra 1 byte e 100 MiB inclusi. Senza librerie native l’elenco delle ABI è vuoto. Le ABI ammesse sono `armeabi-v7a`, `arm64-v8a`, `x86` e `x86_64`, con almeno una a 64 bit. I test sui due manifest uniti verificano che i tre marcatori Wear siano esclusivi dell’APK per il polso.

## Dati e ritiro

Il telefono trova la capability `fluidweather_wear` anche con le risorse ridotte della release. Su R38 i servizi dell’orologio hanno filtri separati.

- `WeatherListener` accetta solo il percorso esatto `/fluidweather/watch/v1/meteo`. La stringa `payload` viene decodificata con il codec di `:wear-contract`. L’ultima versione leggibile resta in `noBackupFilesDir/meteo-v1.json`, scritta con `AtomicFile`. Un messaggio più vecchio, danneggiato o di versione futura non sostituisce una copia buona.
- `WatchBridge` usa il ruolo `Watch` di `engine-wear-sync` per gli stati e le ricevute sotto `/fluid-wear/`. In W5 il servizio potrà chiedere il ridisegno delle complicazioni.

Al lancio, `WeatherStore` interroga il Data Layer per tutti i nodi. Un ritiro o una lettura riuscita senza l’elemento svuota file e schermata. Una lettura fallita lascia la copia. Una risposta partita prima di una notifica non può annullarla. Per il passaggio a FW-19 occorrerà anche ritirare il percorso R38 dal telefono.

Le scadenze della testata e del controllo delle allerte sono quelle di `weather.complications(nowMillis)`. In assenza di un fix il contratto non porta un fuso orario e l’ora del dato segue l’orologio. In presenza del posto si usa il suo fuso. Quando manca del tutto l’istantanea si usa la lingua del polso finché il telefono non invia la propria. Il testo CAP resta nella lingua dell’ente.

## Aggiornamento

Per chiedere il giro GPS, tirare dalla cima oppure girare la ghiera oltre l’inizio. Con TalkBack usare l’azione «Aggiorna». La soglia del dito e della corona continua è `FluidWearDimens.DiscMedium`. Una ghiera a scatti richiede tre scatti. Dopo 300 ms senza altri movimenti il polso considera conclusa la rotazione. L’arco segue il gesto e il feedback aptico scatta al rilascio.

`RefreshController` accoda `aggiorna` vuoto e chiama `flush()`. La ricevuta «Registrato» lascia la richiesta in attesa di un’istantanea con ora di generazione più recente. Il rifiuto o la scadenza dopo 60 secondi producono «Non riuscito». Dopo una riapertura un evento ancora valido conserva la scadenza originaria. In R39 si potrà sostituire `R38RefreshList` con l’implementazione FW-22 senza toccare la pagina o il controller.

## Prove

`:wear:testDebugUnitTest` verifica il manifest unito e genera gli scatti PNG in `wear/build/w4/`. Le prove usano un orologio rotondo da 192 o 225 dp a densità doppia, una previsione di prova a Forlì e un avviso sintetico. Le icone sono vettori Android. Per W5 `weatherIcon(iconCode)` dà la risorsa per il codice diurno o notturno del contratto.

Sul Galaxy Watch 7 con S25, in W6, verificare quanto segue insieme alle prove di [TELEFONO.md](TELEFONO.md).

- Consegna a processo chiuso, primo avvio, perdita della posizione, scadenze, cambio lingua e unità, ritorno dalla disconnessione e cancellazione anche dopo riavvio.
- Ritiro e pulizia delle ricevute su Play services reale. La lettura al polso usa l’host `*` documentato per [DataClient](https://developers.google.com/android/reference/com/google/android/gms/wearable/DataClient). L’helper R38 usato per il ritiro dal telefono e la pulizia delle ricevute genera invece un URI senza host. Verificare che sparisca soltanto l’elemento richiesto.
- Scorrimento, sensibilità della ghiera, aptica, azione TalkBack, caratteri grandi, gesto breve e inversione. Controllare i tre esiti del giro e la ricezione di avvisi lunghi.
- Entrata e uscita dalla modalità ambient, aggiornamento al minuto, protezione del pannello, riduzione delle animazioni e consumi a schermo spento.
