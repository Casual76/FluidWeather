# Orologio · Esiti delle prove W6

## Seconda sessione · 17/12/2026, 16:56–17:32

Anticipata dall'engine col sì di Alessio. Stessi dispositivi e stesso quadrante, APK `staging` da `6b1c668`, copione
[PROVE-W6-2.md](PROVE-W6-2.md) con gli orari spostati di due ore. Always-on acceso dal menu dell'orologio. Verbale sul PC in
`D:\fluidweather-qa\6b1c668\ESITI-W6-2.md`. Controllo finale dell'engine: PASS alle 17:33, dispositivi come prima.

| # | Esito | Che cosa si è visto |
|---|---|---|
| **D1** | OK | Il primo dato arriva al polso appena finita la configurazione, senza aprire le Impostazioni né tirare. |
| **D2** | OK | La ghiera scorre soltanto, confermato da Alessio con quella vera. Il tiro col dito aggiorna. |
| **D3** | **KO sul pannello** | Vedi sotto. |
| **D4** | OK | «11°» con l'icona. |
| **D5** | OK | Con la posizione revocata si legge «Posizione non disponibile», mai «Aggiornato». |
| **D6** | Non guardato | Il mese minuscolo resta da vedere. |
| **D7** | OK in parte | Dopo la cancellazione il polso si svuota in meno di 2 secondi e il meteo torna da solo dopo 33. Il telefono era in rete, non isolato come il 16/12. |
| **Sfondo animato** | Approvato da Alessio | «Le nuvole non sono fantastiche, ma va bene così», «tutto rapidissimo e fluido». Circa 12 fotogrammi al secondo ad app ferma, 62 scorrendo. |

### D3: il dato viene ridisegnato, ma il pannello non lo mostra

| | Nei log | Letto da Alessio in always-on |
|---|---|---|
| Dato nuovo, 17:02:53 | «3 spazi aggiornati su 3», quadrante ridisegnato, nessuna riprova | Alle 17:04:30 ancora «Pioggia» invece di «Spente» |
| Scadenza, 17:25:00 | Allarme puntuale e ridisegno nello stesso istante | Verso le 17:26 ancora «Pioggia» invece di «—» |

- **La parte dell'app funziona:** allarme, richiesta e conferma. Il disegno nuovo c'è anche nella cattura, ma il pannello è in
  `DOZE_SUSPEND` e tiene l'immagine di prima.
- **Log e catture non bastano** a dare D3 per superato: conta solo quello che si legge al polso.
- **Vale per ogni valore,** non solo per «Nessuna».
- **Non provato:** se il pannello si aggiorni da solo dopo più di due minuti, e come si comportino altri quadranti.
- **Conseguenza:** l'app non può correggere quello che resta a schermo. Deve scrivere qualcosa che resti vero anche da
  fermo, quindi con un'ora. La forma la sceglie Alessio.
- **Decisione di Alessio (18/12):** il quadrante resta com'è, con «Nessuna» quando non c'è un'allerta. Proposte scartate:
  «✓ 17:00» (ora dell'ultimo controllo) e «Nessuna» con l'ora sotto. Il limite del pannello in always-on è accettato.

## Prima sessione · 16/12/2026

**Sessione:** 16/12/2026, 17:54–19:07, Galaxy Watch 7 + S25, APK `staging` da `2f937ed`, quadrante Sporty Classic,
copione [PROVE-W6.md](PROVE-W6.md). Operatore Claude Opus 5.5 terziario. Verbale completo sul PC in
`D:\fluidweather-qa\2f937ed\ESITI-W6.md`. Controllo finale dell'engine: PASS, dispositivi come prima.

### Verifica decisiva: la timeline delle complicazioni

- **Schermo acceso: sì.** A telefono scollegato la temperatura è passata a «—» alle 18:45:00, come previsto.
- **Always-on: no.** Ultimo disegno alle 18:27:38, `nextDrawTimeMillis` fermo alle 18:28:00. Alle 18:42 si leggeva
  ancora «Nessuna» allerta, con scadenza calcolata alle 18:40. Riaccendendo lo schermo è comparso subito «—».
- **Non provato:** se in always-on il quadrante ridisegna quando arriva un **dato nuovo**. Durante la prova il telefono
  era fermo di proposito.
- **Limite:** always-on acceso con `settings put global ambient_enabled 1`, non dal menu dell'orologio.

### I 33 punti

| Esito | Punti |
|---|---|
| OK (6) | 11, 14, 19, 21, 22, 27 |
| OK con risposta (1) | 10: lontano dal telefono i dati passano dal cloud di Google, già scritto in «Dati e privacy» |
| OK in parte (12) | 2, 3, 4, 7, 9, 13, 16, 17, 18, 20, 28, 29 |
| KO almeno in parte (5) | 1 (D1), 12 e 15 (D2), 23 (D4), 25 (D3) |
| Pendenti (9) | 5, 6, 8, 24 (servono 13 ore di storia del barometro), 26, 30, 31, 32, 33 |

### Difetti e decisioni

| # | Che cosa succede | Correzione decisa |
|---|---|---|
| **D1** | Il primo dato non parte dalla Home del telefono, anche se il polso dice «Apri Fluid Weather sul telefono». Succede installando prima l'app sull'orologio e dopo «Cancella tutti i dati». | Aprire l'app basta: se al polso non è ancora arrivato niente, il telefono cerca l'orologio e fa un giro GPS. |
| **D2** | Uno scatto della ghiera in cima, o uno scorrimento veloce verso l'alto, avvia l'aggiornamento. | La ghiera **scorre soltanto**. Si aggiorna col dito, come preferisce Alessio, e con l'azione TalkBack. |
| **D3** | In always-on resta scritto un valore scaduto. Per «Nessuna» allerta è un'informazione di sicurezza. | L'orologio chiede da sé il ridisegno alla scadenza e riprova se Wear OS rifiuta o non risponde. Se nella prossima prova Sporty Classic ignora anche i dati nuovi in always-on, si cambia il testo di «Nessuna». |
| **D4** | «Temperatura adesso» senza gradi: Sporty Classic preferisce `MONOCHROMATIC_IMAGE` quando la sorgente lo offre. | La sorgente offre solo `SHORT_TEXT`, con icona e gradi. |
| **D5** | Con la posizione revocata l'esito dice «Aggiornato». | Nessun «Aggiornato» quando la risposta non porta il meteo. |
| **D6** | Le date mostrano «17 Dic». | Mese minuscolo in italiano. |
| **D7** | Dopo una cancellazione a telefono isolato, al ritorno resta «Meteo non disponibile» per oltre un minuto, finché non si tira. | Il primo invio riparte da solo dopo la cancellazione e riprova se l'archivio è ancora chiuso. |

**Richiesta nuova di Alessio:** lo sfondo animato come sul telefono. Si riusa il cielo vivo di `core-ui`, fermo in
always-on.

### Da guardare nella finestra successiva

1. Always-on acceso **dal menu** dell'orologio. Un dato nuovo dal telefono (per esempio °C → °F) cambia il quadrante
   senza accendere lo schermo? È la prova che chiude D3.
2. Una scadenza in always-on con la nuova richiesta di ridisegno.
3. Quante volte in una giornata normale «Nessuna» diventa «—» con il telefono vicino. Il controllo vale 25–30 minuti.
4. Fluidità e consumo dello sfondo animato.
5. I punti pendenti. Per le allerte (26) c'è l'avviso giallo del vento in Toscana dalle 19:00 del 17/12 alle 00:59 del
   18/12, e quello della pioggia fino alle 23:59 del 18/12.

**Come misurare:** `dumpsys activity service com.samsung.android.watch.watchface.sportyclassic/.SportyClassicWatchFaceService`,
campi `lastDrawTimeMillis`, `nextDrawTimeMillis`, `isAmbient`, `lastComplicationUpdate` (UTC) e tipo per `ComplicationSlot`.
In always-on `screencap` non è affidabile.
