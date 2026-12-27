# La 2.2.2 sopra la 2.2.1 su un emulatore · copione del 27 dicembre

Circa 25 minuti, sul PC e senza Alessio. Si guarda solo quello che sul computer non si può provare: l'aggiornamento con la firma vera, il
Keystore vero, i file di MapLibre, la rete che cade davvero.

**Emulatore:** Android 14 o più recente, 360–420 dp di larghezza. Mai un dispositivo vero: ogni comando porta `-s emulator-XXXX`. Prima di
cominciare `pm list packages dev.pampa.fluidweather` deve essere vuoto. **Chiavi:** solo finte, che cominciano per `FINTA-`.

## Giro A · con la firma vera (15 minuti)

`dev.pampa.fluidweather`: la 2.2.1 pubblicata (codice 29, SHA-256 `28a91bab354a18f49b0b0ad2abc31e6a59cbab11ca102fe6eceb25e4452976ff`),
poi la 2.2.2 firmata (codice 30).

| # | Che cosa | Esito atteso |
|---|---|---|
| A1 | 2.2.1, primo avvio fino in fondo. Tre località inventate, in un ordine riconoscibile, la seconda scelta. Un Momento. In **Servizi e chiavi** `FINTA-uno` per OpenWeatherMap e `FINTA-due` per un altro servizio. Aprire il radar per un minuto. | — |
| A2 | `adb install -r` della 2.2.2, poi aprire toccando l'icona, cronometrando. | `Success`, `firstInstallTime` uguale. Home in pochi secondi. Le tre località nello stesso ordine, scelta la seconda; il Momento c'è; le due chiavi risultano «Salvata». **La finestra delle novità non esce.** |
| A3 | Togliere una località, riordinare le altre due, chiudere l'app dai recenti e riaprirla. | L'ordine nuovo è rimasto, e quella tolta non torna. |
| A4 | Modalità aereo, poi tirare giù la Home per aggiornare. Aspettare un minuto. Togliere la modalità aereo. | L'attesa finisce da sola e l'app dice che la rete manca. Tornata la rete i dati si aggiornano senza toccare niente, entro un minuto. |
| A5 | Radar: spostare il cursore su una zona con pioggia e su una senza. | Dice quanta pioggia c'è, oppure che non piove, oppure che il dato manca: mai un campo vuoto. |
| A6 | **Impostazioni, Dati e privacy, Cancella tutti i dati**: leggere la riga e la conferma, poi confermare. Aprire Servizi e chiavi, le località, i Momenti, il radar. | La riga dice che se ne vanno anche le chiavi e che restano impostazioni, località e Momenti. Dopo: nessuna chiave salvata; località e Momento ci sono ancora; il radar si apre (la prima mappa può restare bianca 7–15 secondi, è noto). L'app non si chiude da sola. |
| A7 | `logcat -d` solo dell'app, mai `-c`: cercare `FINTA-` e `FATAL`. | Nessuna riga con `FINTA-`. Nessun arresto. |
| A8 | `adb uninstall dev.pampa.fluidweather`. | `pm list packages -u` non la trova più. |

## Giro B · le chiavi rovinate (5 minuti, con `adb root` sulla firmata o con la copia di debug)

| # | Che cosa | Esito atteso |
|---|---|---|
| B1 | Salvare `FINTA-tre`, `am force-stop`, cambiare un byte del file (comando nel [copione del 26](2026-12-26-EMULATORE.md)), riaprire l'app sulla Home. | Compare l'avviso «Le chiavi salvate si sono rovinate». |
| B2 | Subito, mentre l'avviso è ancora lì, andare in **Impostazioni, Servizi e chiavi**. Uno scatto appena la pagina è ferma. | L'avviso se ne va e **non copre il titolo**: lo stesso messaggio si legge in cima alla pagina. |
| B3 | «Ho capito», uscire, chiudere l'app e riaprirla. | Non torna né l'avviso né il messaggio. |

Un KO ha i passi per rifarlo, uno scatto e le righe del registro dell'app. Se il tempo manca si salta il giro B, mai la disinstallazione.
