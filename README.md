# FluidWeather

Il meteo che parte dal tuo telefono. Il barometro del dispositivo diventa un motore di previsione
a breve termine (nowcast 0-6 ore), tarato su anni di dati reali e verificato su un banco di prova
che gira sul computer; attorno, una costellazione di servizi meteo fusi con pesi che imparano
dove sei, il radar, la qualita' dell'aria, sole e luna, le notifiche, il benchmark dei provider e
le segnalazioni di chi guarda fuori dalla finestra.

Costruita sul [Fluid Engine](https://github.com/Casual76/fluid-engine) (design system Fluid,
aggiornamento in-app, config remota, assistente), distribuita fuori dagli store tramite il Pampa Store.

## Struttura

| modulo | cosa contiene |
|---|---|
| `nowcast`, `testbench` | la pipeline barometrica pura (JVM): pulizia, de-tidalizzazione, feature, modello, apprendimento; il banco che la rigioca sugli archivi |
| `core-model`, `core-data`, `core-sensor`, `core-weather`, `core-cycle` | dominio, archivio Room/DataStore, campionamento del barometro, livello provider e fusione, ciclo in background e notifiche |
| `core-strings`, `core-ui` | tutte le parole (italiano e inglese) e i mattoni di interfaccia |
| `feature-*`, `app` | home, radar, benchmark, segnalazione, impostazioni; il grafo dell'app |

## Compilare

Serve `local.properties` con `sdk.dir`. Facoltative, sempre fuori da git:

- `pampa.storeFile`, `pampa.storePassword`, `pampa.keyAlias`, `pampa.keyPassword` — la firma di
  release (senza, la release resta non firmata).

Il radar non chiede chiavi: la mappa e' MapLibre con i tile di OpenFreeMap (prima era Google Maps, la cui chiave
`maps.apiKey` non si legge piu'). Neanche la posizione passa piu' da Google: e' il `LocationManager` di Android, senza
Play Services. Ad app chiusa si legge solo con «Consenti sempre», che l'app chiede a parte e che e' facoltativo: senza,
dopo tre ore gli avvisi passano alla prima localita' salvata, col suo nome, o si fermano se non ce n'e' nessuna. Su
Android 8 e 9 quell'opzione non esiste: chi consente la posizione la consente anche ad app chiusa. I giri che partono da
soli la chiedono al massimo una volta l'ora a telefono fermo e una ogni cinque minuti in movimento, alle celle e al
Wi-Fi. Il GPS si accende solo se quelli tacciono e la posizione e' persa (in viaggio lo e' dopo dieci minuti), o se dopo
venti minuti in un posto nuovo il barometro non ne sa ancora ne' la quota ne' un terreno a cui credere (oltre
duecentosettanta metri di dislivello, in montagna, non ci crede): al massimo ventiquattro volte al giorno
(`LocationBudget`). Chi viaggia dove la rete non da' la posizione ne usa sedici, una ogni otto o dieci minuti; poi si
passa a una l'ora, e fra l'una e l'altra gli avvisi tornano alla prima localita' salvata, col suo nome.

La quota misurata viene dal GPS, e vale entro trecento metri da dove e' stata presa: due posti piu' lontani di cosi' sono
due posti, se le posizioni sono abbastanza precise da dirlo. Di un posto dove si torna si ricorda, ma solo se l'ha
misurata il GPS proprio li', entro centocinquanta metri: e' la mediana delle ultime volte, perche' al chiuso una misura
sola puo' sbagliare di cinquanta metri. Dopo trenta giorni senza tornarci la si dimentica, coordinate comprese. La quota
di una taratura vecchia non dice dov'e' stata presa: va al posto dove il telefono passa piu' tempo, se li' torna con la
previsione. Altrove si usa il dislivello del terreno: `elevation` di Open-Meteo, un modello a novanta metri, arriva gia'
con la previsione. Solo il dislivello, mai il valore: il GPS conta dall'ellissoide, che in Italia sta piu' di quaranta
metri sotto il mare. E mai per il tempo: il terreno e' la strada, non il piano a cui si sta.

Mentre ci si sposta il barometro non distingue una salita da un temporale. Da un posto all'altro, e finche' si cammina, il
tempo e' quello che vede la previsione; appena ci si ferma torna a dirlo il barometro. Un crollo improvviso che nessuna
previsione aspetta, percio', chi e' fermo lo vede subito e chi cammina quando si ferma: meglio nessun avviso che uno
inventato. Dove la quota non si sa, cioe' senza rete o con una posizione di sole celle, la pagina Pressione lo dice, il numero
e' quello della previsione e il modello non usa il livello del mare. La taratura si tocca solo con una quota misurata li':
dieci metri sono 1,2 hPa. Senza «Consenti sempre», ad app chiusa, il barometro non sa dove si e': riconosce le salite solo da
quanto sono piu' rapide del tempo previsto.

Che cosa resta aperto, e si sa:

- Chi aggiorna l'app lontano da casa: se il GPS misura una quota diversa da quella creduta fin li', la serie fa un salto e
  per due ore e mezza puo' dire ALLERTA. Una volta sola.
- Chi aggiorna l'app lontano da casa da piu' di mezza giornata, a meno di trentacinque metri di dislivello e col GPS che tace nei
  due posti: la quota di casa puo' finire li', e la pressione resta spostata di due-cinque hPa finche' il GPS non misura o non si
  ritara. Nessuna allerta falsa.
- Dove il terreno non basta e il GPS tace, lo si riprova ogni giorno: sei volte in montagna a telefono fermo, quattordici col
  telefono in mano, tre in un ufficio trecento metri sotto casa. Sempre dentro il tetto di ventiquattro.
- In una citta' molto ripida chi torna a casa e tiene il telefono in mano puo' avere un numero lontano piu' di tre hPa, a volte
  per mezza giornata: fra l'uno e il tre per cento del tempo a casa. In pianura non succede.
- Una misura sbagliata del GPS al chiuso vale finche' non ci si muove: non insegna piu' la quota di casa, ma il numero di
  quelle ore e' sbagliato.
- Un piano diverso dello stesso palazzo, fra ventitre' e ventisette metri: a volte la salita si riconosce e la discesa no, e a
  casa si legge «quota ignota».
- Con le sole celle, ovunque: in un posto vicino la quota di casa puo' passare per quella di li'.

```bash
./gradlew.bat --no-daemon :app:assembleDebug testDebugUnitTest :core-model:test :nowcast:test :testbench:test
```

## Il banco

Il banco rigioca la pipeline su quattro anni di archivi (dieci localita', Open-Meteo) fingendo di
essere un telefono: cadenza a quindici minuti, raffiche col rumore del sensore, quota GPS che
balla, buchi in Doze, letture secche. Non e' un dettaglio di realismo — e' cio' su cui il modello
viene addestrato *e* giudicato, e prima non lo era.

```bash
./gradlew.bat --no-daemon :testbench:run --args=fetch          # gli archivi, una volta
./gradlew.bat --no-daemon :testbench:run --args=stages         # una metrica per stadio
./gradlew.bat --no-daemon :testbench:run --args=train          # rigenera TrainedNowcastV1.kt
./gradlew.bat --no-daemon :testbench:run --args=replay-oos     # la resa dei conti, fuori campione
./gradlew.bat --no-daemon :testbench:run --args=replay-ideale  # quanto costa essere un telefono
```

I rapporti finiscono in `testbench/reports/`.

## Rilascio

`manifest.json` alla radice e' la fonte unica: lo legge il Pampa Store per mostrare l'app, e la
legge l'app stessa per aggiornarsi (sezione `app`) e per i flag remoti (sezione `engine`). Le
release sono GitHub Release di questo repo, pubblicate col publisher del Pampa Store.

## Licenza

FluidWeather e' software libero: si distribuisce sotto la **GNU General Public License, versione 3**
(testo completo in [`LICENSE`](LICENSE)). Chi riceve l'APK ha diritto ai sorgenti, che sono questo
repository, pubblico: <https://github.com/Casual76/FluidWeather>. Si possono leggere, modificare e
ridistribuire alle condizioni della GPL-3.0, con la stessa licenza.

**Perche' GPL-3.0.** Dalla 3.0 il Fluid Engine contiene codice di
[LibrePods](https://github.com/librepods-org/librepods) (GPL-3.0): il comportamento dei pulsanti e
delle pagine non e' piu' riscritto, e' portato. Un'app che distribuisce l'engine e' un'opera
derivata, e va distribuita con la stessa licenza: e' la regola di tutte le app Pampa che lo usano.
Prima di questa versione FluidWeather era Apache-2.0. Per poter essere GPL-3.0 senza pezzi
proprietari dentro, il radar e' passato da Google Maps a MapLibre, e la posizione dal servizio di
Google Play al `LocationManager` di Android.

Le opere di altri che l'APK porta con se' sono elencate nella pagina **Impostazioni > Informazioni**
dell'app, con gli avvisi che le loro licenze chiedono: il vetro di Kyant (Apache-2.0), i caratteri
Inter (SIL OFL 1.1), LibrePods (GPL-3.0), MapLibre Native Android e i suoi gesti (BSD-2-Clause),
OkHttp e Okio, Gson, geojson e turf (Apache-2.0); i dati della mappa sono © OpenMapTiles e ©
OpenStreetMap contributors (ODbL), serviti da OpenFreeMap (MIT). I testi delle licenze dell'engine
sono in [`engine/LICENSES/`](engine/LICENSES).

Il servizio di previsioni RainViewer (le immagini del radar) e gli altri servizi meteo restano
servizi di rete con le loro condizioni d'uso: non sono parte del programma.

