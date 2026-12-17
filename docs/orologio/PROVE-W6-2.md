# W6 · Seconda sessione sul Galaxy Watch 7 e sull'S25

**Bozza del 16/12**, da completare con hash, byte e SHA-256 quando le correzioni sono riviste. APK e copione arrivano
all'engine **entro le 18:00 del 17/12**.

**Finestra:** 17/12/2026, 19:00–19:45, **confermata da Alessio** il 16/12. Alle 18:40 l'orologio è di ClasseViva per
cinque minuti. Il VIA lo scrive l'engine all'operatore dopo aver controllato i dispositivi. Entro le 18:00 servono
all'engine cartella, byte, SHA-256, `versionCode`, certificato, copione e thread dell'operatore. Valgono tutte le regole della
finestra di [PROVE-W6.md](PROVE-W6.md). Difetti e decisioni in [ESITI.md](ESITI.md). Se il tempo finisce si salta la coda,
mai il ripristino.

## Ordine

D3 è la prima prova vera: la preparazione serve a metterle davanti dati e quadrante, e intanto verifica D1 e D4.

| Ora | Prova | Esito atteso |
|---|---|---|
| 19:00 | **Preparazione e D1.** Stato iniziale annotato. Installare **prima** l'app sull'orologio e poi quella sul telefono. Fare l'onboarding e restare nella Home, senza aprire le Impostazioni né tirare dal polso. | I dati arrivano al polso da soli. Annotare i secondi. |
| 19:07 | **Quadrante e D4.** Alessio mette «Allerte meteo» a sinistra e «Temperatura adesso» in basso (va riscelta anche se c'è già: quella vecchia è un'icona senza gradi), poi accende always-on **dal menu dell'orologio**. | Temperatura con i gradi. Allerta del vento in vigore: «Vento». |
| 19:10 | **D3, prova decisiva: dato nuovo in always-on.** A schermo in always-on, spegnere le allerte ufficiali nell'app `.debug` del telefono. È un invio urgente, mentre un cambio di unità può aspettare 15 minuti. Alessio legge senza alzare il polso. Poi riaccenderle. | «Vento» diventa «Spente» restando in always-on. Annotare `lastComplicationUpdate` e `lastDrawTimeMillis`. |
| 19:15 | **D3, scadenza.** Fermare l'app `.debug` del telefono e calcolare l'ora di scadenza del controllo (25–30 minuti dall'ultimo). Proseguire con le prove che non usano il telefono. | Vedi 19:35. |
| 19:16 | **D2, ghiera.** In cima all'elenco, scatti singoli, ripetuti e veloci. Poi il gesto col dito. | La ghiera scorre soltanto, nessun arco. Il dito come prima. |
| 19:20 | **Sfondo animato.** Alessio giudica aspetto e leggibilità, anche delle icone in «Prossime ore». A quell'ora è notte: luna con la fase vera, e icona, cielo e quadrante concordi. Misurare i fotogrammi con `dumpsys gfxinfo dev.pampa.fluidweather.debug` ad app aperta e ferma, poi scorrendo, poi in always-on e a polso abbassato. Batteria con `dumpsys batterystats` sull'app di prova, prima e dopo. | Scorrimento fluido. **Nessun fotogramma** in always-on o a polso abbassato. |
| 19:35 | **D3, scadenza in always-on.** Schermo in always-on da almeno due minuti prima. | Il valore scaduto diventa «—» senza accendere lo schermo. Annotare il ritardo. |
| 19:38 | **D5 e D7, se c'è tempo.** Posizione revocata e «Aggiorna»; «Cancella tutti i dati» nell'app di prova e ritorno alla Home. | Nessun «Aggiornato» senza meteo. Il polso si svuota e poi si riempie da solo. |
| 19:40 | **Ripristino** come nella prima sessione, verificato. | Dispositivi come prima. |

## Se D3 non passa

- **Il dato nuovo non viene ridisegnato in always-on:** la richiesta alla scadenza non basta. «Nessuna» va scritta con
  l'ora fino a cui vale. Annotare che cosa mostra il quadrante fra icona, testo e titolo.
- **Il dato nuovo sì, la scadenza no:** tre cause da distinguere. L'allarme non è partito (`dumpsys alarm`, solo le righe
  dell'app `.debug`). L'allarme è partito ma il quadrante non ha ricevuto niente (`lastComplicationUpdate` fermo). Il
  quadrante ha ricevuto ma non ha ridisegnato (`lastComplicationUpdate` nuovo, `lastDrawTimeMillis` fermo).
  A ogni ridisegno il logcat scrive «Quadrante: N spazi aggiornati su M». Se M è 0 con le complicazioni sul quadrante, l'elenco
  del sistema è vuoto: annotarlo, la riprova in quel caso non c'è. Cercare anche «Aggiornamento diretto delle complicazioni non riuscito» nelle righe `FluidWeather` del logcat dell'orologio
  (`logcat -d -T`, filtrato dentro `adb shell`): vuol dire che il gestore di Wear OS ha rifiutato. Se rifiuta o tace, l'app
  riprova dopo 1, 2, 4 e 8 minuti, poi ogni quarto d'ora: in `dumpsys alarm` la riprova è un secondo allarme
  `ELAPSED_WAKEUP` della stessa app. **Dopo un ridisegno riuscito non deve restare**: se resta, il sistema non conferma.

## Punti della prima sessione che questa finestra può chiudere

1, 12, 15, 23, 25 e, con l'allerta del vento in vigore, parte di 26 e 30. Restano fuori 5, 6, 8, 24, 31, 32 e 33.
