# W2 · Dati dal telefono all’orologio

Il telefono invia una sola istantanea GPS. Il quadrante e l’app Wear leggono gli stessi dati.
L’app Wear dichiara la capability `fluidweather_wear` e usa lo stesso identificativo e la stessa
firma dell’APK del telefono, compreso il suffisso `.debug` nelle prove.

## Ricezione per W4

- Le chiavi condivise sono in `WatchProtocol` di `:wear-contract`. Dal passaggio a R39 (FW-19) l’elemento
  urgente è `/fluid-wear/status/meteo-dati`. Il campo `fws` della DataMap contiene lo stato codificato da
  `FluidWearFormat`. Nel `payload` resta il JSON UTF-8 v1 di `WatchWeatherCodec`, massimo 16 KiB.
  `updatedAtMillis` coincide con `generatedAtMillis` e la scadenza è quella della previsione.
- Il servizio sul telefono ascolta soltanto gli eventi del polso e la capability. Il polso riceve
  lo stato anche ad app chiusa e recupera gli arretrati con `pullStatuses()` all’apertura.
- Per aggiornare, il polso accoda un evento dell’engine di tipo `aggiorna`, contenuto vuoto e TTL di
  60 secondi, e chiama `flush()`. La ricevuta conferma la registrazione della richiesta. L’istantanea
  arriva anche quando il contenuto è invariato. WorkManager riunisce i tiri ravvicinati nel lavoro
  unico `watch-refresh` con `KEEP`. Il telefono riusa il giro GPS se è iniziato da meno di tre minuti,
  la generazione è invariata e il fix è ancora valido entro 2 km. La soglia è più breve della cadenza
  di campionamento più rapida (5 minuti). Se è in corso un giro il telefono ricontrolla il risultato
  appena finita l’attesa. Solo se serve parte un giro manuale GPS senza località di ripiego.
- Una posizione assente è distinta da una posizione valida senza meteo. In particolare un giro a
  più di 2 km dal fix non fornisce né meteo né allerte per quel fix.
- Un giro in cui la posizione non arriva non manda niente: al polso resta l’ultimo meteo, col suo posto e la
  sua ora, fino alla sua scadenza. Vale solo se il permesso c’è, sul telefono c’è ancora un’ultima posizione
  e un meteo è già stato consegnato. A permesso tolto parte subito «posizione assente», che svuota il meteo;
  a dati cancellati vale il ritiro descritto sotto.
- Fa eccezione «Aggiorna» dal polso, che aspetta una risposta. Nello stesso caso il telefono rimanda l’ultimo
  meteo, col suo posto e la sua ora, e aggiunge `positionMissed: true`: il polso scrive «Posizione non trovata».
  La versione del messaggio resta 1. Un polso non aggiornato ignora il campo e mostra lo stesso meteo con
  «Aggiornato»; un telefono non aggiornato non lo manda, e il polso si comporta come prima. Verdetto e allerte sono
  quelli dell’ultimo giro che sapeva dov’era, con le loro ore: un’allerta controllata da poco resta al polso finché
  vale il suo controllo.
- La fonte di ogni allerta comprende l’ora di emissione, nella lingua del telefono, come chiedono i termini di
  MeteoAlarm.
- La previsione scade a `staleAfterMillis`. Un’osservazione usata nella testata può scadere prima,
  a `current.staleAfterMillis`. Un controllo delle allerte vale solo nello stato `ok` e nell’intervallo
  da `alertsCheckedAtMillis` incluso ad `alertsValidUntilMillis` escluso. Il primo è il download o la
  riconvalida del feed. La durata è la maggiore fra cadenza del ciclo e 15 minuti, più i 10 minuti di cache del feed.
  L’inizio e la fine degli avvisi CAP possono cadere prima di quella scadenza.
- In W5 il polso calcola le tre specifiche con `weather.complications(nowMillis)` alla propria ora.
  Per le allerte, solo `none` conferma che non ce ne sono. `off`, `not-covered` e `unavailable` sono distinti.

## Che cosa vogliono dire i numeri

Il formato del messaggio non cambia. Dal 21/12/2026 `rainPercent` e `kind` di un'ora valgono da quell'ora alla successiva
con qualunque fornitore, massima e minima sono del giorno intero del posto (assenti se non è coperto) e l'icona del giorno
segue la regola unica di `DailyAggregate.kindOf`. Il telefono manda i numeri già giusti, quindi vale anche per un orologio
non aggiornato. Se manca la stima fresca delle prossime ore ma le ore hanno la percentuale, il polso scrive «Manca solo il
dettaglio delle prossime 6 ore».

Dal 22/12/2026 `rainPercent` è la percentuale di tutta l'app, con radar e barometro già dentro (`WeatherSnapshot.hoursAt`), e
la prima ora è quella in corso, che al polso resta finché dura. Le tre percentuali di `nowcast` sono un'altra cosa: il
giudizio del solo barometro sulle finestre 0–1, 1–3 e 3–6 ore, come nella pagina Nowcast del telefono.

## Aggiornamento dalla R38

Al primo avvio, anche quello provocato da `MY_PACKAGE_REPLACED`, `WatchPhone.install()` riprende i
ritiri. Il file `impronta` della R38 vale come richiesta di ritiro anche se vuoto, perché precedeva
il primo put. Rimane fino alla riuscita della pulizia, anche senza polso collegato. La nuova
`impronta-stato` parte assente, così una consegna sul vecchio percorso non frena il primo meteo
sul nuovo. In caso di cancellazione nel frattempo resta il segnale durevole `watch-withdraw`.

- Solo telefono aggiornato. Al ritiro del vecchio elemento il polso R38 si svuota. Ignora lo stato
  nuovo e, se si tira, può ricevere la conferma ma non il meteo.
- Solo polso aggiornato. Il polso elimina la copia locale R38 e ignora l’elemento vecchio del
  telefono. Anche qui «Aggiorna» può scadere dopo la conferma.
- Con entrambi aggiornati, aprire l’app sul polso recupera anche uno stato pubblicato prima
  dell’installazione. Se manca ancora, serve la prima consegna del telefono.

## Invio e ritiro

Il primo contatto parte dalla Home dopo l’onboarding, con permesso di posizione e archivio pronto.
Lo stesso percorso serve al ritorno della rete, quando l’app sul polso diventa raggiungibile,
al riavvio del processo con polso noto e al termine di una cancellazione, anche se il telefono
resta nella stessa Activity. Il lavoro vive nello scope dell’app. Uscire dalla Home interrompe
solo l’attesa dell’interfaccia. I tentativi sono serializzati e ricontrollano la generazione e
l’impronta prima di iniziare. Il giro precedente al wipe resta vincolato alla sua epoca.

La ricerca con esito negativo vale per il processo e per la generazione correnti. Un errore
temporaneo di Play services lascia riprovare al prossimo ingresso. Gli eventi della capability,
le Impostazioni e «Aggiorna» possono sempre segnalare la presenza del polso. Un evento che elenca
il polso vale anche se la ricerca dei nodi scade.

Se l’archivio è ancora chiuso, per esempio subito dopo un cambio di account, il primo contatto
riprova per circa un minuto. Un giro che finisce senza consegnare il meteo mette in pausa i successivi
per 1, 2, 4, 8 e poi 15 minuti, misurati senza l’ora di sistema: rientri e ritorni della rete aspettano la scadenza e ne fanno uno solo.
Se il giro era riuscito e mancava soltanto l’invio, durante la pausa il tentativo seguente rispedisce senza altro GPS.

Senza rete il telefono aspetta prima di avviare un giro GPS per l’orologio. Alla scoperta del
polso il segnale iniziale del bus non consuma il primo invio con una previsione parziale.
Il giro GPS completa anche il controllo delle allerte. I giri ordinari continuano a essere
osservati con un polso noto anche se il primo meteo non è ancora arrivato.

L’impronta registra anche se al Data Layer è già stato consegnato almeno un messaggio con meteo.
Un giro offline può avere un fix valido e nessuna previsione GPS. Quell’invio lascia aperta
la ricerca del primo meteo e al rientro si rifà il giro anche se il fix ha meno di tre minuti.
Se esiste già una consegna con meteo sul nuovo percorso,
a processo freddo il telefono riprende l’osservazione per il polso noto senza cercarlo di nuovo.

Ogni giro lascia in memoria l’ultimo risultato GPS, anche a orologio
scollegato. La cancellazione lo azzera. Solo con l’app collegata il telefono osserva il bus dei
widget, compone il messaggio e verifica la capability prima di inviarlo. Un singolo esito negativo
salta l’invio. Alla scomparsa confermata della capability il telefono interrompe l’osservazione e
dimentica l’orologio anche per gli avvii futuri. La riga delle Impostazioni resta visibile durante
le transizioni fra pagine. Finché il tasto dello Store è spento serve l’app installata sul polso
per vederla. Con il tasto acceso comparirà anche per proporre l’installazione.

L’impronta ignora l’ora di generazione. Fra due invii ordinari passano almeno 15 minuti. Una modifica
in attesa viene ricalcolata alla fine dell’intervallo finché il processo resta attivo. Alla ripartenza
il telefono rilegge l’impronta su disco. Se ha già inviato i dati e il fix è disponibile, aspetta
un giro completo per non perdere nowcast e allerte. Passano subito il primo invio, i cambi di
disponibilità del fix o del meteo, i cambi delle allerte e la risposta a un aggiornamento dal polso. Se quella
risposta era «posizione non trovata», passa subito anche il giro dopo che la trova.
Anche il passaggio da Firenze a Prato parte subito. L’impronta urgente confronta il nome della
località con l’ultimo nome noto, conservato solo come hash. Un nome assente per un errore temporaneo
del Geocoder non segnala uno spostamento.

Alla cancellazione dei dati e al cambio account il telefono elimina il registro, le richieste e le
impronte, ritira il dato anche con l’orologio scollegato e attende un nuovo giro GPS prima di ripubblicare.
Dentro il guardiano dei dati restano soltanto la cancellazione locale e i segnali durevoli fuori dal
backup. Dopo il rilascio, il telefono usa `FluidWearDataLayer.wildcard()` e `deleteDataItems` con
`FILTER_LITERAL` sia su `wear://*/fluid-wear/status/meteo-dati` sia su `wear://*/fluidweather/watch/v1/meteo`.
Attende entrambe le cancellazioni. Per il put usa la richiesta urgente di `requestFor()` e conserva
`mutate` per limitare l’attesa di ciascuna operazione a 60 secondi e seguire i put tardivi.
Se un’operazione termina oltre il limite vale quanto scritto in «Operazioni che finiscono in ritardo».
Se il ritiro fallisce, WorkManager lo riprova con il lavoro unico `watch-withdraw` e attese crescenti
da 30 secondi. Il telefono riprova anche all’avvio e prima di pubblicare altro. Il tasto dello Store
resta disabilitato da `WATCH_STORE_ENABLED` fino alla release di passaggio coordinata.

## Prove sui dispositivi in W6

Verificare il primo contatto in entrambi gli ordini di installazione, il ritorno dopo riavvio e dopo
una disconnessione Bluetooth, la consegna ad app chiusa, il tempo di risposta a schermo spento e
con risparmio energetico, il cambio di lingua e unità, la revoca del permesso di posizione e il ritiro
durante una disconnessione. Verificare anche la consegna dopo un aggiornamento dello Store di prova.

## Operazioni che finiscono in ritardo

Play services può completare un invio o una cancellazione dopo il timeout di un minuto.

- L’impronta vale solo dopo un invio riuscito e registrato. Prima di ogni invio il telefono vi segna che il
  contenuto è incerto, perché anche un invio fallito può riuscire più tardi. Così, tornando al contenuto di
  prima, per esempio con le allerte spente e riaccese, il meteo riparte subito. Restano la località e il fatto
  di avere già consegnato un meteo. A disco pieno il segno si scrive sopra l’impronta che c’è e l’invio
  parte. Se invece l’impronta non c’è e non si può creare, l’invio non parte: dopo una cancellazione il
  telefono non saprebbe che c’è un meteo da ritirare. Riprova al primo aggiornamento con un po’ di spazio.
- Un invio che arriva dopo «Cancella tutti i dati» rimette il segnale `watch-withdraw`. Il telefono ritira
  subito, e accoda anche il lavoro `watch-withdraw` per il caso in cui il processo muoia o il ritiro fallisca.
  Solo in questo caso il lavoro sostituisce quello già presente, che potrebbe stare finendo. Ne resta sempre uno.
  Se il disco rifiuta anche il segnale, il ritiro resta da fare solo finché il processo è vivo.
- Se il processo è già morto, nessuno sorveglia quell’invio. Perciò, finché resta `watch-await-cycle`, ogni
  processo ripete una volta il ritiro, con le sue riprove. Lo ricorda in memoria, senza scrivere altro.
  `watch-await-cycle` si toglie quando un invio della generazione corrente riesce, anche oltre il minuto. Un
  giro GPS a polso scollegato o un invio fallito non bastano.
- Con un ritiro in sospeso l’impronta non vale. Il ritiro riuscito la svuota prima di togliere il segnale.
- Una cancellazione tardiva può togliere il meteo appena pubblicato. L’impronta si svuota, o non si scrive se
  l’invio è ancora in corso, e il prossimo aggiornamento riparte anche a contenuto uguale. Conta solo la
  cancellazione di `meteo-dati` ancora aperta allo scadere del minuto. Non conta se finisce senza aver tolto
  nulla, né se in ritardo è solo il vecchio percorso. Se il processo è morto, il meteo riparte al primo contenuto nuovo.
- Nel dubbio si ritira. Se il processo si ferma fra un invio riuscito e la sua registrazione, o se la notizia
  di un invio vecchio arriva dopo il meteo nuovo, si toglie anche quello nuovo. L’impronta cade con lui e il
  giro seguente lo rispedisce.
- Si conta sul fatto che Play services esegua le operazioni della stessa app nell’ordine in cui le riceve. Un
  invio di prima del wipe applicato dopo quello del nuovo account, a processo morto, resterebbe fino al meteo successivo.

Due telefoni che scrivono la stessa chiave sullo stesso orologio non sono previsti: il ritiro di uno svuota
il polso fino alla riapertura dell’app sull’orologio.
