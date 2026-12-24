# Prove sui dispositivi dopo i cinque lotti · copione

Versione pubblicata il 24/12/2026, codice degli APK `29a6f34d`, engine R39.2. Le review finali danno GO; qui si guarda solo ciò che le
simulazioni non dicono ([elenco completo](../reviews/2026-12-24-finale.md)). La finestra la fissa `[Fluid engine v4]`, che scrive il VIA.

| APK | Byte | SHA-256 | `versionCode` |
|---|---|---|---|
| `fluidweather-phone-staging-29a6f34d.apk` (S25 e Tab S9) | 29.158.686 | `403950a3e9730ca0971505ec0c9921302dc3432447fe43911ed5565c48976848` | 26 |
| `fluidweather-wear-staging-29a6f34d.apk` | 3.717.023 | `54330bf6346c33f05233361d5996fddca11980219c060ef245a6369c040648dd` | 76 |

Identificativo `dev.pampa.fluidweather.debug`, versione `2.2.0-beta.2-local`, certificato di entrambi (SHA-256)
`f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe`. Sul PC stanno in `D:\fluidweather-qa\29a6f34d\`.

**Regole:** quelle di [PROVE-W6.md](../orologio/PROVE-W6.md) e [PROVE-W6-2.md](../orologio/PROVE-W6-2.md) per S25 e orologio, quelle di
[COPIONE-TAB-S9.md](../fase8/COPIONE-TAB-S9.md) per il tablet. In più:
- Un VIA per blocco. Senza VIA nessun comando, nemmeno `adb devices`. Se il tempo finisce si salta la coda, **mai il ripristino**.
- La posizione di Alessio non esce: niente nome del posto, coordinate o catture della Home col GPS nel verbale. Per le immagini si usa il
  posto salvato «Bologna».
- I gesti di Alessio si chiedono uno alla volta: «Alessio, per favore: …».
- Per ogni punto: OK, KO o non provato, che cosa si è visto, ora. Un KO ha un modo per rifarlo.

## Permessi, e come si toglie

L'app di prova chiede, uno alla volta e solo dalle sue schermate: posizione precisa, posizione «Consenti sempre», notifiche, attività fisica,
esclusione dal risparmio della batteria. Gli altri del manifest non si chiedono: rete, avvio, vibrazione, sveglie esatte, servizio in primo piano.
«Installa app sconosciute» non si concede. L'app dell'orologio non chiede niente. I permessi se ne vanno con la disinstallazione:
`pm uninstall --user 0 dev.pampa.fluidweather.debug` su S25 e tablet, `pm uninstall dev.pampa.fluidweather.debug` sull'orologio. Mai `-k`. Dopo,
`pm list packages -u` non deve più trovarla.

**Prova che l'app vera non si tocca.** Prima e dopo, su ogni dispositivo, `dumpsys package dev.pampa.fluidweather` in sola lettura, tenendo solo
`versionName`, `versionCode`, `firstInstallTime`, `lastUpdateTime` e `ceDataInode` dell'utente 0. Il confronto resta sul PC; nel verbale solo
«identici» o «diversi». `ceDataInode` cambia se i dati vengono cancellati o l'app reinstallata. Se qualcosa è diverso: fermarsi e scriverlo.

## Blocco 1 · S25 e Galaxy Watch 7, 15:20–16:00

Alessio sta vicino **una volta sola**, all'inizio, per circa 20 minuti (punti A). Il resto lo fa l'operatore.

| Ora | Chi | Prova | Esito atteso |
|---|---|---|---|
| 15:20 | A | **Orologio collegato:** debug senza fili acceso; se serve, codice di abbinamento nel campo privato. | — |
| 15:22 | | Stato iniziale annotato: `font_scale`, TalkBack, risparmio energetico, Doze, always-on, app vera. Installare orologio e telefono. Primo avvio: posizione precisa, «Consenti sempre», notifiche. Accendere le allerte ufficiali e il riepilogo giornaliero, con l'ora fra 3 minuti (la sveglia non è esatta). Aggiungere «Bologna» e «Sydney». | Ogni permesso è chiesto una volta e spiegato. |
| 15:27 | A | **Home a occhio:** scorrere, tirare per aggiornare, passare tre volte da «Bologna» a «Sydney» e ritorno. | Fluida. Il nome del posto si legge. Danno fastidio il nome che cambia misura, il sole che cambia prima del cielo, le scritte durante l'aggiornamento? |
| 15:31 | A | **Telefono e orologio insieme:** pioggia, massima e minima, allerta se c'è. | Dicono la stessa cosa. |
| 15:33 | A | **TalkBack,** lo accende e lo spegne lui: tessere Orario e Giornaliero, barra. | Giornaliero dice «Minima» e «Massima». L'Orario è faticoso: difetto già noto, dire quanto. |
| 15:36 | A | **«Cancella tutti i dati»** nell'app di prova, col riepilogo (e l'allerta, se c'è) in tendina e l'app aperta sull'orologio. La tendina la legge lui, prima e dopo: niente catture. | Nessun avviso dell'app in tendina; orologio vuoto in pochi secondi. |
| 15:40 | | **Alessio è libero.** Rifare il primo avvio. Nome nella barra al 200% (`font_scale`, poi rimesso), solo con «Bologna» e «Sydney». | Nome intero. |
| 15:43 | | **Ad app chiusa:** ora di «Ultima posizione» dalla Diagnostica; app tolta dai recenti (mai `force-stop`), un minuto di attesa a schermo acceso, che se no il telefono si blocca; «Aggiorna» dal polso; di nuovo la Diagnostica. Il lavoro periodico forzato non va bene: WorkManager lo rinvia. | «Ultima posizione» è del momento del tiro, e «Posto dell'ultimo giro» dice «Dove sei». |
| 15:47 | | **Fluidità,** scrcpy a 0: `dumpsys gfxinfo` con la Home ferma 30 secondi, scorrendo, cambiando posto. | Scorrimento senza scatti; da ferma non più di 30 fotogrammi al secondo. |
| 15:51 | | **Riepilogo rapido** contro titolo della Home, stesso minuto, per «Bologna», «Sydney» e, se si trova, un posto dove piove adesso. | Il riepilogo non dice «Dati sulla pioggia non disponibili» mentre la Home parla di pioggia. |
| 15:54 | | **Ripristino:** via le due copie `.debug`, ogni valore riletto, app vera identica, debug senza fili dell'orologio spento per ultimo. | Dispositivi come prima. |

Il quadrante e le complicazioni di Alessio **non si toccano**: in questa finestra non si provano.
**Se c'è un'allerta in vigore,** leggere livello e testo su Home, avviso e orologio («Arancione» e «Grave» per la stessa allerta è già noto).
**M-216, difetto dell'engine da non contare:** tornando a una pagina con lo scorrimento veloce, la barra può restare senza vetro da ferma. Annotare
in quale pagina.

## Blocco 2 · Tab S9, 16:00–16:20

Senza Alessio. Al permesso di posizione si risponde «Non consentire»; si usano «Bologna» e «Sydney».

| Min | Prova | Esito atteso |
|---|---|---|
| 0–4 | **Preparazione** e primo avvio in orizzontale. | — |
| 4–9 | **Due pannelli:** aprire Orario a destra, poi l'elenco dei posti, il riepilogo rapido, «Segnala» e un avviso dentro l'app. `dumpsys gfxinfo` coi modali chiusi e aperti. | La pagina di destra resta, sfocata, dietro ogni modale. Fluidità come coi modali chiusi. **Sospetto da sciogliere:** avvisi dentro l'app e Aria potrebbero mostrare cielo vuoto a destra. |
| 9–12 | **Cielo largo:** la Home di un posto con nebbia o coperto. | Annotare se dietro la testata si vede una colonna più scura. |
| 12–14 | **Rotazione** durante una segnalazione a metà, e con un foglio aperto. | Niente si perde. |
| 14–17 | **Radar** in tema chiaro e scuro; **widget** in una pagina nuova e vuota in fondo alla Home, tolti subito dopo. | Etichette leggibili; colori dei gradi visibili su sfondo chiaro e scuro. |
| 17–20 | **Ripristino** e «tablet libero» all'engine. | Tablet come prima. |

## Fuori da queste finestre

Servono ore, o l'app vera: aggiornamento dalla 2.1.3 con l'archivio di Alessio, quattro ore ad app chiusa, una notte in Doze, GPS al chiuso e
cambio di quota, tempo della query con un mese di archivio, avvisi di pioggia veri. Si propongono ad Alessio dopo gli esiti.

Esiti in `docs/prove/ESITI-2026-12.md`.
