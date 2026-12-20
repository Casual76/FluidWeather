# W6 · Prove sul Galaxy Watch 7 e sull’S25

## Regole della finestra

W6 si svolge **dopo O1**, in una finestra separata prenotata con l’engine. Durata stimata **100 minuti**,
di cui 10 per annotare lo stato iniziale, 15 per abbinamento e installazione, 60 per le prove incluse
quelle di scadenza, 15 per il ripristino. Se un tramonto, un avviso reale o una scadenza non cadono
nella finestra, segnare la prova come pendente. Nessuna pubblicazione.

- L’operatore scarica sul PC i due APK di prova compilati sulla VM. Per l’orologio usa `adb` con debug
  senza fili. Il codice di abbinamento a sei cifre lo chiede l’engine ad Alessio in un campo privato.
  Escluderlo da chat, log e verbale.
- Il quadrante è di Alessio. Prima annotare nome, spazi e complicazioni presenti. Solo Alessio mette e
  toglie le complicazioni. Anche «orologio scollegato» è un gesto suo. Nessun comando su Bluetooth,
  rete o modalità aereo.
- Prima di ogni variazione leggere e verbalizzare i valori di TalkBack, dimensione del testo e ambient,
  e sull’S25 anche risparmio energetico, stato di Doze, bucket di standby dell’app `.debug` e lingua
  dell’app `.debug`. La lingua si cambia **solo per l’app di prova** (lingua per app di Android 13+,
  `cmd locale set-app-locales dev.pampa.fluidweather.debug …`), mai per tutto il sistema dell’S25.
  Doze e bucket si forzano solo sull’app `.debug` e si riportano allo stato annotato. Il riavvio del
  telefono (punto 2) o dell’orologio si fa **solo con il consenso esplicito di Alessio**, chiesto al momento.
  Nel `finally`, anche se la prova si interrompe, ripristinare tutti i valori annotati e verificare con
  Alessio che abbia rimesso ogni complicazione al suo posto. Disinstallare solo le copie `.debug` di prova. **Come ultimo
  comando spegnere il debug senza fili**.
- Sull’S25 usare sempre `--user 0`. Mai `wm`, mai gli utenti 10 e 150, niente `dumpsys notification`.
  Non aprire la FluidWeather release di Alessio né il foglio di condivisione. Tutti i ritiri, le cancellazioni
  e i cambi account del copione riguardano esclusivamente i dati di prova.
- **Verifica decisiva**. Con un dato valido nell’app Wear, Alessio seleziona le sorgenti sul proprio
  quadrante. Confrontare i valori sul quadrante con l’app e, a telefono scollegato, osservare almeno
  un cambio previsto dalla timeline. Ripetere in ambient e registrare gli orari dei disegni. L’anteprima
  dell’editor da sola non prova il supporto. Se il quadrante legge sempre e solo il valore predefinito,
  verbalizzarlo e rivedere il progetto prima del via libera. Occorreranno il valore corrente come
  predefinito e un ricalcolo alla scadenza, con misura di ritardo e consumo.

## APK da usare

Usare la coppia `staging` prodotta sulla VM con `:app:assembleStaging` e `:wear:assembleStaging`.
Sono due APK ottimizzati con R8, con risorse ridotte e debug disattivato. Entrambi hanno identificativo
`dev.pampa.fluidweather.debug` e firma debug della VM. Verificare che soltanto l’APK Wear abbia i tre
marcatori del contratto Store v1.1. Registrare per ciascun file percorso, byte, SHA-256 e impronta del
certificato, poi confrontarli dopo il trasferimento. L’impronta attesa su entrambi è
`f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe`.
Il collegamento allo Store dalle Impostazioni del telefono resta disabilitato fino al passaggio coordinato.
Quando sarà abilitato, sia debug sia staging devono aprire `com.pampa.store.debug`.

## Dalla review di W2 (telefono che manda i dati)
1. Provare entrambi gli ordini di installazione. Finito l’onboarding, con permesso di posizione, aprire
   solo la Home. Cronometrare il primo meteo senza Impostazioni o tiro dal polso. Ripetere dopo «Cancella
   tutti i dati». Verificare anche la consegna di `CAPABILITY_CHANGED` a processo morto e al ritorno del Bluetooth.
2. Consegna ad app chiusa e latenza degli elementi urgenti; dopo il riavvio del telefono (Play services lento all'avvio).
3. Verificare il ritiro a orologio scollegato e l’ordine fra un put tardivo e il delete successivo.
   Dopo la cancellazione a telefono isolato, annotare separatamente il ritorno del polso, quello della rete,
   la prima posizione e la prima temperatura. Provare sia con Home aperta sia riaprendola, senza tirare.
4. «Aggiorna» dal polso (TTL 60 s): lavoro a schermo spento, in Doze, con risparmio energetico, con l'app in un bucket
   di standby ristretto; fix GPS in background senza `ACCESS_BACKGROUND_LOCATION`; cosa mostra il polso se dopo
   «Registrato» il giro non parte.
5. Pulizia di eventi e ricevute (`forget`), nessun accumulo nel Data Layer.
6. Consumo: scritture urgenti all'ora e risvegli dell'orologio.
7. Stesso `applicationId` e stessa firma, `.debug` con lo Store di prova.
8. Telefono senza Play services o con versione vecchia: nessuna notifica di sistema aprendo le Impostazioni.
9. Cambio di lingua e unità, revoca del permesso di posizione, viaggio oltre i 2 km.
10. Orologio su Wi-Fi/LTE lontano dal telefono: i dati passano dal cloud di Google? Allineare la frase privacy.
11. Versione di Wear OS del Galaxy Watch 7 (Galaxy Wearable) e comportamento della capability.

## Adozione R39 sul Watch 7

12. Ripartire dai due APK R38 con meteo presente e tre complicazioni attive. Ripetere nei due ordini
    di aggiornamento, prima con i dispositivi vicini, poi con il polso scollegato.
    - Aggiornare solo il telefono ad app chiusa. Verificare il ritiro di `/fluidweather/watch/v1/meteo`
      alla riconnessione anche senza aprire le Impostazioni. Il vecchio polso si svuota. Aggiornarlo e
      aprirlo per recuperare lo stato `/fluid-wear/status/meteo-dati` già presente.
    - Aggiornare solo il polso. Il meteo precedente deve sparire da app e quadrante. Una ricevuta del
      vecchio telefono da sola non deve dare «Aggiornato». Aggiornare il telefono e verificare il primo
      meteo senza tiro anche se il contenuto è uguale.
    - Ripetere i punti 1–5, 13–21, 23–29 e 33 con i due APK nuovi. Dopo «Cancella tutti i dati» controllare
      entrambi i percorsi, anche al ritorno del collegamento e dopo un put tardivo. Confrontare icone,
      percentuali, assenza di titoli e descrizioni sul quadrante Sporty Classic. In always-on annotare
      quello che si legge sul pannello, separatamente dal ridisegno registrato (D3 in [ESITI.md](ESITI.md)).

## Dalla review di W4 (app sull'orologio)
13. Con tre elementi di prova, verificare che la pulizia usi solo `wear://*/` e percorsi letterali per evento e
    ricevuta, lasciando intatto il meteo. «Cancella tutti i dati» svuota il polso anche ad app chiusa e dopo un riavvio.
14. Consegna ad app chiusa: primo avvio con l'elemento già presente, ritorno dopo una disconnessione Bluetooth, ritiro
    fatto a orologio scollegato.
15. In cima provare uno scatto, poi molti scatti veloci e una risalita rapida da metà elenco.
    Non deve apparire l’arco e non devono partire vibrazione o aggiornamento.
16. Tocco: tirare per aggiornare contro scorrimento, swipe-to-dismiss e trascinamento in diagonale; fluidità dell'arco.
17. Con posizione revocata o risposta senza meteo l’attesa finisce con il solo avviso in pagina.
    Provare anche il telefono lontano e il giro oltre 60 secondi. Verificare «Non riuscito» alla scadenza.
18. TalkBack: azione «Aggiorna» raggiungibile, ordine di lettura, intestazioni, annunci, ghiera con TalkBack.
19. Provare il testo grande al massimo di One UI Watch e il contrasto reale sul pannello.
    Nelle ore e nei giorni l’icona della condizione deve restare visibile anche al massimo.
    Nelle ore di domani e nelle date degli avvisi verificare «17 dic» in italiano e «17 Dec» in inglese.
20. Ambient: entrata e uscita, aggiornamento al minuto, burn-in, low-bit, consumo, avvio del processo a ogni `DATA_CHANGED`.
21. Dopo l’installazione via `adb` dell’APK staging (R8) verificare la capability `fluidweather_wear` dal telefono.

## W5 · Quadrante e correzioni delle review

22. Alessio aggiunge le tre sorgenti ad app chiusa. Annotare nome del quadrante, tipo di
    ciascuno spazio e versione di Wear OS. Nell’editor italiano cercare «Temperatura adesso», «Pioggia nelle
    prossime ore» e «Allerte meteo». Verificare i campioni 15°, 60% e «Vento» con triangolo pieno e due
    punti esclamativi. Senza dati, dopo la scelta devono sparire i campioni e comparire i trattini. Nessuna Tile.
23. Controllare temperatura con solo il grado, icone giorno e notte, leggibilità a colori e in ambient,
    tinta scelta dal quadrante. Su Sporty Classic deve arrivare `SHORT_TEXT` con gradi e icona. Provare temperatura
    negativa e cambio a °F. Verificare che il tocco apra l’app Wear anche a processo chiuso e su «—».
24. Confrontare la pioggia con il massimo delle tre finestre sul telefono. Provare anello da 0 a 100,
    gradiente dell’accento e spazio per solo testo. Distinguere lo 0% con nuvola dal dato mancante con nuvola barrata,
    anche negli spazi che disegnano soltanto l’anello e l’icona.
    Annotare se il quadrante nasconde testo, rampa o icona.
25. A telefono scollegato attendere la prima scadenza fra osservazione e previsione, poi quella del
    nowcast (un’ora dal verdetto), o viceversa. Annotare orari previsti, passaggio effettivo a «—» e
    latenza a schermo acceso e in ambient. Attivare l’always-on dal menu. A schermo spento confrontare
    scadenza arrotondata, consegna dell’allarme, `lastComplicationUpdate` e `lastDrawTimeMillis`. Al ritorno
    del collegamento verificare anche se un cambio °C → °F ridisegna il quadrante senza accenderlo.
26. Con avvisi di prova a inizio e fine noti, verificare «Nessuna» solo durante il controllo valido,
    triangolo e sintesi dell’avviso più grave durante le sovrapposizioni, ritorno all’avviso residuo
    e «—» alla scadenza del controllo. Triangolo vuoto per «Nessuna» e dato scaduto, triangolo barrato
    per «Spente» e «—» da zona non coperta. TalkBack deve distinguere tutte e quattro le situazioni.
27. Con TalkBack sentire una sola descrizione per spazio, unità di temperatura, evento completo e gravità,
    stato della copertura e controllo scaduto. Per «Nessuna» ascoltare l’ora di fine validità in italiano
    e in inglese americano. Cambiare lingua sul telefono lasciando invariata la lingua
    del polso. Controllare anche la leggibilità dei sette caratteri su spazi stretti.
28. Ritirare il dato a processo chiuso e durante una disconnessione. Verificare che tutte le complicazioni
    si svuotino e non riappaiano alla vecchia scadenza CAP. Dopo cambio account e invio tardivo del precedente
    deve tornare il nuovo dato anche a meteo invariato. Contare i risvegli senza nuovi payload.
    Verificare che resti un solo allarme per il prossimo cambio e nessuno dopo il ritiro, l’ultima
    scadenza o la rimozione di tutti gli spazi. Controllare il ripristino dopo aggiornamento e riavvio.
29. Nell’elenco verificare il cielo animato e l’ora in formato 12 o 24 ore del telefono che sparisce
    scorrendo. Dopo il tiro l’arco pieno deve restare oltre 2,5 s, con «In coda» per TalkBack.
    Ripetere il gesto durante l’attesa e contare una sola richiesta. Verificare l’ora locale del polso
    in ambient anche con allerta e testo grande. Con TalkBack trovare «Aggiorna» una volta sulla riga
    «Adesso» o sull’avviso vuoto e anche sull’elenco a riposo. Interrompere la pulizia dopo una ricevuta
    e riaprire l’app. Controllare che spariscano solo le coppie evento/ricevuta chiuse e già inviate.
30. Provare «Yellow High-temperature Warning» (Caldo/Heat) e «Flash Flood Warning» (Piena/Flood).
    Controllare «!» su allerta lieve o moderata e «!!» su grave o estrema. Con evento non riconosciuto
    leggere la gravità. TalkBack deve mantenere l’evento originale dell’ente. Provare «Pioggia», «Tempor.»,
    «Incendi» e «Valanga» negli spazi stretti. Il renderer di prova riduce il testo per farlo entrare.
31. Confrontare i passaggi con gli orari esatti. Per gli orari che non cadono sul minuto, il termine viene
    arrotondato per difetto e l’inizio futuro per eccesso. Un minuto parziale fra «Nessuna» e un
    avviso deve mostrare «—». Quando l’elenco è pieno (cinque avvisi) e nessuno è in vigore, aspettarsi
    «—» anche se è stato scartato un sesto avviso. Gli avvisi futuri restano consultabili nell’elenco.
    Il successivo avviso noto deve comparire sul quadrante al suo inizio utile.
32. Verificare che al primo cambio giorno/notte delle ore ricevute cambi solo l’icona. Confrontare ora del
    polso e ora del dato nello stesso fuso. In caso di correzione all’indietro dell’ora nel periodo valido,
    i dati devono restare disponibili. Il caso è riprodotto anche nei test con orologio simulato.
33. Riaprire più volte l’app nello stesso processo dopo un aggiornamento. Dopo la prima pulizia riuscita
    non devono ripartire le stesse cancellazioni. Un errore deve restare ritentabile e una ricevuta tardiva
    deve essere eliminata anche dopo la scadenza locale.

## Note sulla tabella dei pericoli (review W5 R2)

- Riconosciuti anche i nomi reali MeteoAlarm fuori dall’Italia: «Moderate coastalevent warning» (ES) → Mare,
  «Moderate avalanches warning» (FR) → Valanga, «icy surfaces» (DE) e «Moderate icing on ships» (NO) → Gelo,
  «Gale» e «gale-force gusts» (NO, DE) → Vento.
- Casi accettati e da ricordare: «Freezing Fog» → Nebbia; «Freezing Spray», «Storm», «Tropical Storm»,
  «Hurricane» e «Tornado» → la gravità (nessun pericolo indovinato).
