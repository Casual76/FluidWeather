# F3 B - contratto della presentazione home

Implementazione UI nativa Compose, engine 3.0.5 e dipendenze fissate esistenti. Nessuna esecuzione Gradle/build/device, commit o push da B. Parent responsabile di integrazione e QA.

## Interfacce e file

- `HomeRainOverview(brief: WeatherBrief?, locationName: String, modifier: Modifier, nowMillis: Long? = null)` ? pubblico e isolabile nei test. L'orologio opzionale serve ai test; in produzione si aggiorna ogni 30 secondi solo in RESUMED, ed esce dalla composizione con la testata lazy.
- `HomeRainPresentation` contiene policy pure per headline, finestra ETA e segmentazione della timeline; non valuta il meteo, non interroga provider/radar e non trasforma la previsione in stato presente.
- `HomeScreen` consuma `state.weatherBrief` e `rememberHomeState(..., active = !coveredByPage)` forniti da A. La testata resta l'item `header`, escluso da GridDragController, fuori dagli ID delle tessere. `HomeWidget.ordered`, ordine completo persistito, aperture e requestedWidget restano nel flusso esistente.
- Nuovi `home_rain.xml` EN/IT e `RainSourceFormatter` in core-strings. I dati di dettaglio continuano a provenire da HomeUiState.
- `SkyState` aggiunge solo parametri finali con default, senza Android: precipitation e assessmentKnown. I chiamanti widget/preview precedenti mantengono la resa precedente. Policy pura `forRendering` e `sceneMotionAllowed`; stessa pipeline in SkyPalette/SkyPainters/WeatherScene.

## Gerarchia e accessibilit?

Localita e condizioni/temperatura compatte precedono la frase pioggia (`heading` semantico), la prossima transizione e il limite essenziale. Un solo pannello usa il backdrop esistente; una fascia tonale da MaterialTheme stabilizza il contrasto. Tipografia e forme sono token del tema. Niente temperatura a 108sp, righe in card separate, CTA inerti o nuove catture. La timeline segue subito la risposta; provenienza compatta e tempi originali restano accessibili sotto. Font grandi possono andare a capo senza maxLines/ellissi/altezze fisse. Lo scroll della griglia e libero: rimosso lo snap dell'intera testata che poteva saltare righe al 200%.

Parent QA integration: the first real phone capture showed a repeated long timeline legend and
two source paragraphs occupying too much of the first viewport. The visible legend now lists only
the distinct states; full intervals/amounts remain in its single accessibility description. Each
source has a compact original-time/age line; a Fluid Plain button expands all original interval,
source and download facts. It yields to scrolling and exposes its expanded state for TalkBack.
Main answer and essential precision caveats require no expansion. The inner tonal band is slightly
translucent using the theme surface, with the existing glass backdrop still shared.

La timeline ha una sola descrizione accessibile con intervalli, stati e quantita realmente disponibili. Nessuna semantica duplicata per rettangolo/pixel. I buchi hanno tratteggio diagonale; zero reale resta un segmento noto. Non vengono mostrati quantitativi prorati quando un intervallo e tagliato. Date/ore usano TimeFormats e locale; fuso da WeatherZones.resolve(place.zoneId, null, device), con fallback del dispositivo dichiarato. Parent integration carries known matching snapshot/context zone in the brief place before falling back to device zone. The approximate radar time bucket retains its full source resolution, even when its lower bound has just passed; elapsed time does not narrow prediction precision.

## Fedelt?

MODEL WET/DRY ? sempre stima recente; il radar DRY significa assenza di eco e non prova al suolo. Conflitto, incertezza e indisponibilit? hanno frasi proprie. Nessuna misura locale ? inventata dal sensore. Un ETA richiede evidenza radar, stato utilizzabile e assenza di conflitti/limiti di scadenza; viene soppresso se gi? passato al rendering. Si presenta una fascia assoluta di almeno 10 minuti, con circa, non un countdown. L'et? usa timestamp della fonte, fine intervallo fisico e download originali; mai evaluatedAt. Provenienza corrente e accumulo precedente restano distinguibili. Il limite MODEL avverte della possibile interpolazione oraria e dell'assenza di un arrivo attendibile. Nessuna conversione dBZ/mm.

## Cielo e movimento

La condizione corrente del brief alimenta il cielo; l'assessment presente determina se sono ammessi pioggia/neve/lampi. Unknown e conflitto mantengono l'atmosfera ma sopprimono precipitazioni certe. Il cielo usa gli stessi pennelli: ombre nuvole e foschia sono modulate nella stessa pittura, senza layer GPU decorativi aggiuntivi. Conservati qualit? adattiva e passo massimo 30Hz. Frame e transizioni colore condividono il gate qualit? non STATIC, decorative motion, running, lifecycle RESUMED. running ? falso se coperto o dopo l'uscita della testata dal viewport. Reduced motion elimina anche animazione della pillola compatta, ritorno animato in cima e animateItem della griglia.

## Test scritti, non eseguiti

- `HomeRainPresentationTest`: modello wet/dry qualificato, radar no echo, conflitto/unknown, ETA scaduto e finestra radar, interpolazione, stale indisponibile, buchi vs zero, duplicati, clipping senza prorata, fusi e locale.
- `SkyAssessmentPolicyTest`: backward compatibility, soppressione pioggia con assenza/conflitto/dry, wet corrente e gate motion/qualit?/lifecycle.
- `HomeRainOverviewTest` in app/androidTest: risposta e timeline senza scroll a 360/411dp, heading unknown e conflitto localizzati, assenza azioni click/long-click dell'overview, layout testo a 2x senza overflow e timeline raggiungibile. Viewport sintetico 760dp; nessuna intera app o sorgente finta. App aggiunge soltanto ui-test-junit4 e debug ui-test-manifest, con BOM engine.composeBom. Runner/versioni AndroidX test erano gi? presenti.

Parent deve compilare, eseguire test e verificare su device disposizione reale (status bar e chrome inclusi), leggibilit?, gesto di riordino escluso sulla testata, scenari meteorologici, lingue, 200% e riduzione movimento. L'assenza di azioni semantiche non certifica da sola tutti i gesti della griglia. Non sono dichiarati TalkBack verificato, accuratezza C2 o confronto prestazioni C6 entro il 10%.

The focused Compose suite now includes a source-details expand/collapse test. Initial Android17
execution failed before layout assertions in Espresso's removed reflective InputManager.getInstance
path (wiring passed). The official AndroidX Test release notes document the fix in stable
Espresso3.7.0: https://developer.android.com/jetpack/androidx/releases/test#espresso-3.7.0 .
App test-only dependency now explicitly selects3.7.0 through versions-app.gradle; engine and
production dependency versions are unchanged. Actual rerun results must be recorded by parent.

## Leggibilità (22 dicembre 2026)

- **Testo bianco sul cielo.** Testata e primo avvio dichiarano dove scrivono (`SkyText`) e il cielo si fa più profondo lì sotto (`TextOnSky`): il gradiente scende tutto insieme e le nuvole dietro le scritte sono nuvole in ombra, con poco chiaroscuro perché non sembrino un temporale. Appena sotto e ai lati tornano luminose, e il confine lo fanno le nuvole. Niente veli scuri, niente aloni intorno al testo. Almeno 4,5:1 con ogni tempo e a ogni ora: lo pretendono `LiveSkyContrastTest` (l'aritmetica, anche a metà fra un tempo e l'altro) e `HeaderOnSkyTest` (i pixel, col cielo della Home vera e con quello dei telefoni senza shader). Dove il cielo è già scuro non cambia.
- **Sole e luna.** Stanno nel cielo libero a destra del testo e ci fanno tutto il loro arco, da sinistra a destra e più in alto a mezzogiorno: sempre visibili, senza salti e sopra le tessere (`TextOnSky.place`). Col testo doppio passano accanto al numero, la riga più stretta; sul tablet restano nel riquadro della testata. La posizione è quindi meno fedele dell'altezza vera. Quando la testata cambia larghezza ci scivolano (`SkyFollow`). Con poche nuvole (*poco nuvoloso*, *parzialmente nuvoloso*) le nuvole si assottigliano intorno a loro e si vedono sempre; con coperto, pioggia e neve restano nascosti.
- **Un tempo, un cielo.** Poco nuvoloso, coperto, neve, pioggia e temporale si riconoscono senza leggere: lo pretende `HeaderOnSkyTest`. I colori sono in `SkyPalette.sky`, gli stessi per Home, widget e orologio.
- **Titoli dentro le tessere.** «I tuoi momenti» e «Dal Laboratorio» sono una tessera ciascuno: il titolo in cima, una volta sola e con lo stile delle altre (`TileTitle`), è l'intestazione per TalkBack; sotto, i momenti o le pagine separati da un filo, coi loro tasti. Senza momenti resta solo «Aggiungi un momento».
- **Giorno e notte.** Una regola sola per tutte le icone, quella del cielo: è notte quando il cielo non disegna più il sole (`SolarEphemeris.sunUp`; senza un posto, `Celestial.sunUp`). Vale per testata, ore, widget e orologio: lo pretende `SameDayEverywhereTest`.
- **Telefono stretto e testo fino al 200%.** Nessuna parola tagliata o spezzata, nessun valore senza il suo nome: sotto la larghezza che serve si tolgono colonne, o il valore scende sotto il nome (`WordGrid`, `SideOrBelow`, `BesideOrUnder` in `core-ui`). Le tessere a mezza larghezza vanno a tutta riga quando il loro titolo non ci sta. Al 100% le pagine restano quelle di sempre: tabella degli inquinanti, unità accanto ai numeri del grafico della pioggia, giorni alti tutti uguali.
- **Grafici.** Le tacche cadono sulle ore tonde del posto, e le etichette dell'asse sono quante ne stanno senza toccarsi (`TimeAxis`, `HourChart`).
- **Allerte ufficiali.** In Home livello, pericolo e quando («Arancione · Temporali», «Fino alle 18:30»). Area, fonte, ora di emissione, avvertenza e attribuzione a EUMETNET – MeteoAlarm stanno nel foglio, in «Invia a un amico» e nella cartolina.
- **TalkBack.** Ore, date e quantità si dicono come le direbbe una persona (`spokenMoment`, `spokenWhen`), e ogni tasto ha un nome.
- **Le prove.** `HomeReadabilityTest`, `RadarReadabilityTest`, `ReportReadabilityTest`, `SettingsReadabilityTest`, `WidgetReadabilityTest` e `WatchReadabilityTest` misurano ogni scritta a 360 dp (192 al polso), al 100, 115, 130 e 200%, in italiano e inglese, e dicono quale non si legge e perché: tagliata da un riquadro, coperta, sopra un'altra, invisibile, minuscola, con l'unità a capo. Guardano anche numeri animati e assi dei grafici (`core-ui/src/sharedTest`: `ReadableText.kt`, `DrawnText.kt`; che si accorgano di ogni modo di rovinare una scritta lo prova `ReadableTextTest`). Un valore senza nome non si riconosce da solo: chi lo scrive lo dichiara (`says` in `HomeReadabilityTest`). Con `FLUIDWEATHER_SHOTS=<cartella>` salvano anche le immagini.
- **Il vetro nelle prove.** In Robolectric il vetro dell'engine non legge che cosa ha dietro, e immagini e contrasti di tessere, barra e tasti non sono quelli del telefono. Chi misura qualcosa scritto sul vetro usa la regola `RealGlass` (`core-ui/src/sharedTest`), come `HomeGlassTest` (allerte e scheda della posizione) e `GlassOnSkyTest` (etichette, striscia oraria e barra; con `FLUIDWEATHER_SHOTS` guarda tutti i cieli).

## Coerenza (22 dicembre 2026)

- **Temperatura.** Una scala sola e assoluta, `TemperatureColors` in `core-ui`: 22° hanno lo stesso colore d'estate e d'inverno, nella striscia oraria, nelle pagine Orario e Giornaliero, nelle etichette, nei widget. Da zero in su segue le tinte della mappa della temperatura del radar, che arriva già dipinta dal servizio: lo pretende `RadarLegendTest`. Barre e linea hanno attorno un filo scuro (`TemperatureColors.Rim`): dal gelo al caldo si staccano da quello che hanno intorno di almeno 3:1, in alto e in fondo allo schermo (`GlassOnSkyTest`) e nel widget (`WidgetReadabilityTest`). Per cambiarla si cambia l'elenco dei colori, in un punto solo.
- **Azzurro.** È della pioggia e basta. Pressione, vento, umidità e visibilità hanno il loro colore in `WeatherColors`, lontano anche dai gradi della scala; lo pretende `TemperatureColorsTest`. Che i colori arrivino davvero alle schermate lo pretende `HomeWiringTest`.
- **Etichette della testata.** Vetro scuro e fermo come le tessere (`DarkSkyTint`, `GlassTintMode.Fixed`), scritta bianca, il colore solo nell'icona: almeno 4,5:1 su ogni cielo, anche con un'allerta che le spinge sul cielo chiaro. Una tinta che segue lo sfondo lì diventa vetro chiaro, e il bianco sparisce.
- **Scritte dentro le tessere.** I riquadri (striscia oraria, finestre del barometro, dettagli) hanno un fondo più scuro del vetro, non più chiaro, e così le pillole dello stato, sotto il loro colore. Fuori dai riquadri ogni scritta è bianca, titoli compresi, e le secondarie le distingue la taglia: dentro una tessera anche il grigio del tema (`onSurfaceVariant`) è bianco. Almeno 4,5:1 anche in fondo allo schermo, dove il cielo è più chiaro (`GlassOnSkyTest`).
- **Tessere affiancate.** Pressione e Aria sono alte uguali, quanto la più alta delle due.
- **La barra.** I suoi vetri guardano la pagina attraverso un velo (`BarShade`), così stanno tutti dal lato scuro anche sopra la neve. La pillola in alto compare quando le etichette della testata sono passate, e dice il tempo, non il posto: il posto è nella barra.
- **Curve e quadranti.** L'asse di ogni curva copre almeno un tratto fisso (`TimeCurve`): un'umidità ferma sembra ferma. Nella pagina Orario la temperatura copre almeno 6°: sotto, tenue, la fascia dell'incertezza; sopra, sottile, il nastro col colore di ogni ora. L'errore di una fonte parte da zero, con tacche tonde nell'unità di chi legge e il mese accanto al giorno (`ErrorCurveTest`). Il quadrante della pressione mostra la pressione al livello del mare, la stessa nell'arco e nel numero (`PressureGauge`); senza quota lo dice.
- **Icone animate.** Un battito solo per cielo e icone (`LiveSkyMotion.Beat`): si disegnano negli stessi fotogrammi, col passo del `SceneBudget`; chi ne ha uno più lungo entra nei fotogrammi degli altri. «Segnala» usa l'orologio della Home. Ferme quando non se ne vede nessuna, con l'app dietro e col movimento ridotto.
- **Nomi.** Cielo osservato, previsto, sul widget, al polso e detto da Aria: gli stessi nomi (`labelRes`, `LabelsTest`, `StringsTest`). La qualità dell'aria ha la stessa fascia nell'etichetta e nella tessera. Le parole tecniche stanno solo in Laboratorio e Diagnostica, spiegate; una raffica è di vento, i cinque minuti del barometro sono «misure ravvicinate». Aria chiama le pagine col loro titolo (`OpenPageNamesTest`). Prima la massima, poi la minima.
