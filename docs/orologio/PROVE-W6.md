# W6 · Prove sul Galaxy Watch 7 e sull'S25 (copione in costruzione)

Raccolte dalle review indipendenti e dall'engine. Si eseguono nella finestra prenotata dal thread `[Fluid engine v4]`,
con APK di prova di telefono e orologio compilati **sulla VM** (stessa chiave debug, SHA-256
`f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe`, da ricontrollare sul primo APK dell'orologio e
confermare all'engine), scaricati sul PC, verificati (byte, SHA-256, firma) e installati dall'operatore (Claude primario).
Nessuna pubblicazione.

## APK da usare

Usare la coppia `staging` prodotta sulla VM con `:app:assembleStaging` e `:wear:assembleStaging`.
Sono due APK ottimizzati con R8, con risorse ridotte e debug disattivato. Entrambi hanno identificativo
`dev.pampa.fluidweather.debug` e firma debug della VM. Verificare che soltanto l’APK Wear abbia i tre
marcatori del contratto Store v1.1. Registrare per ciascun file percorso, byte, SHA-256 e impronta del
certificato, poi confrontarli dopo il trasferimento. Per l’installazione usare lo Store di prova.
Il collegamento allo Store dalle Impostazioni del telefono resta disabilitato fino al passaggio coordinato.

## Dalla review di W2 (telefono che manda i dati)
1. Primo contatto nei due ordini di installazione; `CAPABILITY_CHANGED` consegnato al servizio del manifest a processo
   morto, anche al ritorno del Bluetooth.
2. Consegna ad app chiusa e latenza degli elementi urgenti; dopo il riavvio del telefono (Play services lento all'avvio).
3. Ritiro con l'orologio scollegato che arriva al polso; ordine fra un put andato in timeout e il delete successivo.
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

## Dall'engine (R39-V)
12. Sensibilità della ghiera nel tirare per aggiornare, vibrazione, icone delle complicazioni.

## Dalla review di W4 (app sull'orologio)
13. `deleteDataItems` con l'URI senza host e con `wear://*/`: con tre elementi presenti se ne toglie uno e gli altri
    restano; «Cancella tutti i dati» svuota il polso anche ad app chiusa e dopo un riavvio.
14. Consegna ad app chiusa: primo avvio con l'elemento già presente, ritorno dopo una disconnessione Bluetooth, ritiro
    fatto a orologio scollegato.
15. Ghiera: `rotaryencoder.lowres` sul Watch 7? tre scatti alla soglia giusta, nessun falso avvio risalendo in fretta.
16. Tocco: tirare per aggiornare contro scorrimento, swipe-to-dismiss e trascinamento in diagonale; fluidità dell'arco.
17. Esiti: vibrazione al rilascio; telefono lontano, posizione revocata («Non registrato»), giro GPS oltre 60 s.
18. TalkBack: azione «Aggiorna» raggiungibile, ordine di lettura, intestazioni, annunci, ghiera con TalkBack.
19. Testo grande al massimo di One UI Watch, contrasto reale sul pannello.
20. Ambient: entrata e uscita, aggiornamento al minuto, burn-in, low-bit, consumo, avvio del processo a ogni `DATA_CHANGED`.
21. APK staging (R8) installato tramite lo Store `.debug`, capability `fluidweather_wear` visibile dal telefono.

## W5 · Quadrante e correzioni delle review

22. Aggiungere le tre sorgenti sul quadrante di Alessio ad app chiusa. Annotare nome del quadrante, tipo di
    ciascuno spazio e versione di Wear OS. Nell’editor italiano cercare «Temperatura adesso», «Pioggia nelle
    prossime ore» e «Allerte meteo». Verificare i campioni 15°, 60% e G Vento. Senza dati, dopo la scelta
    devono sparire i campioni e comparire i trattini. Nessuna Tile.
23. Controllare temperatura con solo il grado, icone giorno e notte, leggibilità a colori e in ambient,
    tinta scelta dal quadrante, eventuali spazi per sola icona e immagine piccola. Provare temperatura
    negativa e cambio a °F. Verificare che il tocco apra l’app Wear anche a processo chiuso e su «—».
24. Confrontare la pioggia con il massimo delle tre finestre sul telefono. Provare anello da 0 a 100,
    gradiente dell’accento e spazio per solo testo. Distinguere 0% misurato da «—» con pista vuota.
    Annotare se il quadrante nasconde testo, rampa o icona.
25. A telefono scollegato attendere la prima scadenza fra osservazione e previsione, poi quella del
    nowcast (un’ora dal verdetto), o viceversa. Annotare orari previsti, passaggio effettivo a «—» e
    latenza a schermo acceso e in ambient. Verificare la ripresa al ritorno del collegamento.
26. Con avvisi di prova a inizio e fine noti, verificare «Nessuna» solo durante il controllo valido,
    triangolo e sintesi dell’avviso più grave durante le sovrapposizioni, ritorno all’avviso residuo
    e «—» alla scadenza del controllo. Provare anche «Spente» e «Fuori» (zona non coperta).
    Se manca un caso reale, annotarlo fra le prove da ripetere senza produrre falsi avvisi pubblici.
27. Con TalkBack sentire una sola descrizione per spazio, unità di temperatura, evento completo e gravità,
    stato della copertura e controllo scaduto. Cambiare lingua sul telefono lasciando invariata la lingua
    del polso. Controllare anche la leggibilità dei sette caratteri su spazi stretti.
28. Ritirare il dato a processo chiuso e durante una disconnessione. Verificare che tutte le complicazioni
    si svuotino e non riappaiano alla vecchia scadenza CAP. Dopo cambio account e invio tardivo del precedente
    deve tornare il nuovo dato anche a meteo invariato. Contare i risvegli senza nuovi payload.
29. Nell’elenco distinguere l’arco pieno prima del rilascio dai tre segmenti fissi dopo 2,5 s di attesa.
    Verificare ora locale del polso in ambient anche con allerta e testo grande. Con TalkBack trovare
    «Aggiorna» una volta sola su «Adesso» o sull’avviso vuoto. Interrompere la pulizia dopo una ricevuta
    e riaprire l’app. Controllare che spariscano solo le coppie evento/ricevuta chiuse e già inviate.
