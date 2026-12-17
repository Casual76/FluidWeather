# W6 · Seconda sessione sul Galaxy Watch 7 e sull'S25

**Definitivo del 17/12.** APK `staging` da `6b1c668`, nella cartella `D:\fluidweather-qa\6b1c668\` del PC.

| APK | Byte | SHA-256 | `versionCode` |
|---|---|---|---|
| `fluidweather-phone-staging-6b1c668.apk` | 28.890.129 | `a7eece29ea8e1f1d51aa79f48226d5212157d7b6e93f042f63a0b8944b2145d3` | 26 |
| `fluidweather-wear-staging-6b1c668.apk` | 3.697.827 | `81f7669fce4ae1abf3270de953a4fc9ef08c00abcbf0419e72e0c221e695beff` | 76 |

Identificativo `dev.pampa.fluidweather.debug`, versione `2.2.0-beta.2-local`. Certificato di entrambi (SHA-256):
`f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe`. I tre marcatori dello Store solo in quello Wear.

**Finestra:** 17/12/2026, 19:00–19:45, **confermata da Alessio** il 16/12. Alle 18:40 l'orologio è di ClasseViva per
cinque minuti. Il VIA lo scrive l'engine all'operatore dopo aver controllato i dispositivi. Entro le 18:00 servono
all'engine cartella, byte, SHA-256, `versionCode`, certificato, copione e thread dell'operatore. Valgono tutte le regole della
finestra di [PROVE-W6.md](PROVE-W6.md). Difetti e decisioni in [ESITI.md](ESITI.md). Se il tempo finisce si salta la coda,
mai il ripristino.

**Precisazioni dell'engine (17/12, controllo preliminare superato):**

- `dumpsys batterystats` si legge soltanto, **mai `--reset`**: azzererebbe le statistiche vere di Alessio.
- Mai `logcat -c`, né sull'orologio né sul telefono: solo `logcat -d -T` con l'ora.
- Prima di misurare i fotogrammi scrcpy dev'essere a 0 su tutti e due: `ps -A -o ARGS | grep -c "[g]enymobile.scrcpy"`.
  `device_close` non ferma il server: ricontrollare alla fine.
- Se D3 prende tutto il tempo si accorcia lo sfondo animato, non il ripristino. **Alle 19:45 l'orologio torna ad Alessio**,
  anche con prove saltate, e l'ora di fine va comunicata all'engine: dopo può toccare a un'altra app sull'S25.

## Ordine

D3 è la prima prova vera: la preparazione serve a metterle davanti dati e quadrante, e intanto verifica D1 e D4.

| Ora | Prova | Esito atteso |
|---|---|---|
| 19:00 | **Preparazione e D1.** Stato iniziale annotato. Installare **prima** l'app sull'orologio e poi quella sul telefono. Fare l'onboarding e restare nella Home, senza aprire le Impostazioni né tirare dal polso. | I dati arrivano al polso da soli. Annotare i secondi. |
| 19:05 | **Allerte accese.** Nell'app `.debug` del telefono accendere le allerte ufficiali: in un'app nuova sono spente. Il controllo arriva solo con un giro nuovo. | — |
| 19:06 | **Quadrante e D4.** Alessio mette «Allerte meteo» a sinistra e «Temperatura adesso» in basso (va riscelta anche se c'è già: quella vecchia è un'icona senza gradi), poi accende always-on **dal menu dell'orologio**. | Temperatura con i gradi. A sinistra «—» fino al giro delle 19:08. |
| 19:08 | **Giro nuovo, col dito.** Almeno tre minuti dopo il giro precedente, altrimenti riusa quello ad allerte spente. Alessio tira dalla cima dell'elenco. Poi leggere l'allarme `RTC_WAKEUP` dell'app: è la prima scadenza fra allerte e temperatura. | L'arco segue il dito. A sinistra «Vento» oppure «Pioggia», che sono tutte e due gialle. Scadenza annotata, 25–30 minuti dopo. |
| 19:10 | **D3, prova decisiva: dato nuovo in always-on.** A schermo in always-on, spegnere le allerte ufficiali nell'app `.debug` del telefono. È un invio urgente, mentre un cambio di unità può aspettare 15 minuti. Alessio legge senza alzare il polso. Poi riaccenderle. Subito dopo, `dumpsys alarm` filtrato sull'app `.debug` dell'orologio. | L'allerta diventa «Spente» restando in always-on. Annotare `lastComplicationUpdate` e `lastDrawTimeMillis`. Nel logcat «Quadrante: 2 spazi aggiornati su 2» e nessun `ELAPSED_WAKEUP` rimasto. |
| 19:15 | **D3, scadenza.** Fermare l'app `.debug` del telefono. Da qui alla scadenza **nessun tiro col dito**: riavvierebbe l'app e sposterebbe la scadenza. Riaccendere le allerte non la rinnova. | Vedi 19:33. |
| 19:16 | **D2, ghiera.** In cima all'elenco, scatti singoli, ripetuti e veloci. | La ghiera scorre soltanto, nessun arco. |
| 19:20 | **Sfondo animato.** Alessio giudica aspetto e leggibilità, anche delle icone in «Prossime ore». A quell'ora è notte: luna con la fase vera, e icona, cielo e quadrante concordi. Misurare i fotogrammi con `dumpsys gfxinfo dev.pampa.fluidweather.debug` ad app aperta e ferma, poi scorrendo, poi in always-on e a polso abbassato. Batteria con `dumpsys batterystats` sull'app di prova, prima e dopo, in sola lettura. | Scorrimento fluido. **Nessun fotogramma** in always-on o a polso abbassato. |
| ≈19:33 | **D3, scadenza in always-on.** All'ora letta alle 19:08, che ha la precedenza su tutto. Schermo in always-on da almeno due minuti prima. | Il valore scaduto diventa «—» senza accendere lo schermo. Annotare il ritardo. |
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
