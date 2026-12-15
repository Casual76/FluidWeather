# W6 · Prove sul Galaxy Watch 7 e sull'S25 (copione in costruzione)

Raccolte dalle review indipendenti e dall'engine. Si eseguono nella finestra prenotata dal thread `[Fluid engine v4]`,
con APK di prova di telefono e orologio compilati **sulla VM** (stessa chiave debug, SHA-256
`f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe`, da ricontrollare sul primo APK dell'orologio e
confermare all'engine), scaricati sul PC, verificati (byte, SHA-256, firma) e installati dall'operatore (Claude primario).
Nessuna pubblicazione.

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
21. APK di release (R8) installato tramite lo Store `.debug`, capability `fluidweather_wear` visibile dal telefono.

## Da W4/W5 (da completare quando finiscono)
- Schermata a elenco su schermo tondo vero, testo grande, TalkBack, always-on.
- Complicazioni sul quadrante di Alessio: temperatura con icona, pioggia, allerta (stati «—», spente, zona non coperta).
