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

## Blocco 1 · S25 e Galaxy Watch 7, 40 minuti

| Min | Prova | Esito atteso |
|---|---|---|
| 0–6 | **Preparazione.** Stato iniziale annotato: `font_scale`, TalkBack, risparmio energetico, Doze, always-on, versione dell'app vera. Installare prima l'orologio, poi il telefono (`--user 0`, `-R`). | — |
| 6–10 | **Primo avvio.** Posizione precisa, poi «Consenti sempre», notifiche. Nelle Impostazioni accendere le allerte ufficiali. | Ogni permesso è chiesto una volta e spiegato; «Più tardi» funziona. I tasti si leggono. |
| 10–14 | **Home.** Nome del posto nella barra col testo di Alessio e al 200% (`font_scale`, poi rimesso). Aggiungere «Bologna» e «Sydney», passare da una all'altra tre volte. Tirare per aggiornare. | Nome intero, o tagliato solo se lungo. Annotare se si nota il salto di misura del nome, il sole che cambia prima del cielo e le scritte durante l'aggiornamento. |
| 14–18 | **Fluidità.** scrcpy a 0. `dumpsys gfxinfo` sull'app: Home ferma 30 secondi, scorrimento, cambio di posto. | Scorrimento senza scatti visibili; a schermo fermo non più di 30 fotogrammi al secondo. |
| 18–23 | **Ad app chiusa.** Chiuderla dai recenti; far partire il lavoro periodico dell'app con `cmd jobscheduler run -f --user 0 dev.pampa.fluidweather.debug <id>` (id da `dumpsys jobscheduler`, solo le sue righe). Poi la Diagnostica dell'app. | Il giro ha trovato la posizione con l'app chiusa. Tempo della lettura delle quote, se la Diagnostica lo dice. |
| 23–27 | **Accordo fra schermate,** stesso minuto: titolo della Home, riepilogo rapido, widget no, orologio, complicazioni. Se piove o sta per piovere, «Segui la pioggia». | Stessa pioggia, stessa massima e minima. **Da guardare in particolare:** il riepilogo non deve dire «Dati sulla pioggia non disponibili» mentre la Home parla di pioggia. |
| 27–30 | **TalkBack,** lo accende Alessio: tessere Orario e Giornaliero, barra, testata. | Giornaliero dice «Minima» e «Massima». Annotare quanto è faticoso l'Orario (difetto già noto). |
| 30–34 | **«Cancella tutti i dati»** nell'app di prova, con almeno un avviso in tendina (un'allerta ufficiale, se c'è) e l'app aperta sull'orologio. Che cosa resta in tendina lo legge **Alessio**: niente catture. | Tendina senza avvisi dell'app, orologio svuotato in pochi secondi, quadrante con «—». |
| 34–40 | **Ripristino:** disinstallare solo le due copie `.debug`, rileggere ogni valore, Alessio controlla le complicazioni, debug senza fili dell'orologio spento per ultimo. | Dispositivi come prima. |

**Se c'è un'allerta in vigore,** nel blocco 1 leggere livello e testo su Home, avviso, orologio e complicazione: colore giusto, stesso livello
(«Arancione» e «Grave» per la stessa allerta è già noto).

## Blocco 2 · Tab S9, 20 minuti

Al permesso di posizione si risponde «Non consentire»; si usano «Bologna» e «Sydney».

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
