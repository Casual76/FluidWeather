# W2 · Dati dal telefono all’orologio

Su R38 il telefono invia una sola istantanea GPS. Il quadrante e l’app Wear leggono gli stessi dati.
L’app Wear dovrà dichiarare la capability `fluidweather_wear` e usare lo stesso identificativo e la stessa
firma dell’APK del telefono, compreso il suffisso `.debug` nelle prove.

## Ricezione per W4

- Le costanti condivise sono in `WatchProtocol` di `:wear-contract`. L’elemento urgente all’indirizzo
  `/fluidweather/watch/v1/meteo` contiene una sola stringa `payload` nella `DataMap`. È il JSON UTF-8 v1
  di `WatchWeatherCodec`, con un massimo di 16 KiB.
- Il servizio dell’engine tratta gli indirizzi `/fluid-wear/`. Su R38 l’orologio deve gestire anche
  l’indirizzo dell’app, leggere l’elemento già presente all’avvio e svuotare la copia locale alla
  cancellazione. Se all’avvio la lettura riesce e l’elemento non c’è più, va rimossa anche l’eventuale
  copia rimasta sul polso.
- Per aggiornare, il polso accoda un evento dell’engine di tipo `aggiorna`, contenuto vuoto e TTL di
  60 secondi, e chiama `flush()`. La ricevuta conferma la registrazione della richiesta. L’istantanea
  arriva anche quando il contenuto è invariato. WorkManager riunisce i tiri ravvicinati nel lavoro
  unico `watch-refresh` con `KEEP`. Il telefono riusa il giro GPS se è iniziato da meno di tre minuti,
  la generazione è invariata e il fix è ancora valido entro 2 km. La soglia è più breve della cadenza
  di campionamento più rapida (5 minuti). Altrimenti parte il giro manuale GPS senza località di ripiego.
- Una posizione assente è distinta da una posizione valida senza meteo. In particolare un giro a
  più di 2 km dal fix non fornisce né meteo né allerte per quel fix.
- La previsione scade a `staleAfterMillis`. Un’osservazione usata nella testata può scadere prima,
  a `current.staleAfterMillis`. Un controllo delle allerte vale solo nello stato `ok` e nell’intervallo
  da `alertsCheckedAtMillis` incluso ad `alertsValidUntilMillis` escluso. Il primo è il download o la
  riconvalida del feed. La durata è la maggiore fra cadenza del ciclo e 15 minuti, più i 10 minuti di cache del feed.
  L’inizio e la fine degli avvisi CAP possono cadere prima di quella scadenza.
- In W5 il polso calcola le tre specifiche con `weather.complications(nowMillis)` alla propria ora.
  Per le allerte, solo `none` conferma che non ce ne sono. `off`, `not-covered` e `unavailable` sono distinti.

Con FW-19 in R39, l’adattatore `WatchPayloadTransport` potrà usare lo stato `meteo-dati` col medesimo
JSON. Durante il passaggio servirà ritirare anche il vecchio elemento R38.

## Invio e ritiro

Il telefono scopre l’app del polso dagli eventi della capability, dalla pagina Impostazioni o da una
richiesta di aggiornamento. Se ha già comunicato con il polso, verifica la connessione anche alla
ripartenza del processo. Solo con l’app collegata osserva i dati del ciclo e del bus dei widget.
Prima di ogni invio ricontrolla la capability raggiungibile. Un singolo esito negativo salta l’invio.
Quando il listener segnala la scomparsa della capability il telefono interrompe l’osservazione e
dimentica l’orologio anche per gli avvii futuri. Senza Google Play services o nodi connessi la riga
nelle Impostazioni resta nascosta.

L’impronta ignora l’ora di generazione. Fra due invii ordinari passano almeno 15 minuti. Una modifica
in attesa viene ricalcolata alla fine dell’intervallo finché il processo resta attivo. Alla ripartenza
il telefono rilegge l’impronta su disco. Se ha già inviato i dati e il fix è disponibile, aspetta
un giro completo per non perdere nowcast e allerte. Passano subito il primo invio, i cambi di
disponibilità del fix o del meteo, i cambi delle allerte e la risposta a un aggiornamento dal polso.

Alla cancellazione dei dati e al cambio account il telefono elimina il registro, le richieste e le
impronte, ritira il dato anche con l’orologio scollegato e attende un nuovo giro GPS prima di ripubblicare.
Dentro il guardiano dei dati restano soltanto la cancellazione locale e i segnali durevoli fuori dal
backup. Dopo il rilascio, il telefono ritira l’elemento con `deleteDataItems` su
`wear://*/fluidweather/watch/v1/meteo` e `FILTER_LITERAL`. Invii e ritiri attendono l’esito di Play
services senza timeout locale perché l’abbandono dell’attesa lascerebbe in corso la scrittura.
Se il ritiro fallisce, WorkManager lo riprova con il lavoro unico `watch-withdraw` e attese crescenti
da 30 secondi. Il telefono riprova anche all’avvio e prima di pubblicare altro. Il tasto dello Store
resta disabilitato da `WATCH_STORE_ENABLED` fino alla release di passaggio coordinata.

## Prove sui dispositivi in W6

Verificare il primo contatto in entrambi gli ordini di installazione, il ritorno dopo riavvio e dopo
una disconnessione Bluetooth, la consegna ad app chiusa, il tempo di risposta a schermo spento e
con risparmio energetico, il cambio di lingua e unità, la revoca del permesso di posizione e il ritiro
durante una disconnessione. Verificare anche la consegna dopo un aggiornamento dello Store di prova.
