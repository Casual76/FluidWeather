# FluidWeather — review generale del funzionamento

- Commit rivisto: `20a7c7885cfcac00b15e5d1c8dea65bd757441c3`, engine `034738700f238d0ca5ce8a461f2d7fd9118a73e8` (R39.1).
- Data: 21/12/2026. Tutto il codice, non un diff. Nessun sorgente corretto, nessun commit.
- Prove rosse: `build/critica/prove-rosse.patch` (test temporanei, tolti dalla worktree). Registro: `build/critica/copertura.md`.
- Percorsi abbreviati: `core-x/…/File.kt` sta per `core-x/src/main/kotlin/dev/pampa/fluidweather/…/File.kt`.

## 1. Giudizio

**L'impianto è solido, alcuni numeri e alcuni avvisi no.** Non ho trovato P0: scritture, cancellazioni, sincronizzazione,
chiavi e cambio di account reggono a quasi tutto quello che ho provato. I difetti veri stanno altrove: in ciò che l'app
*dice* quando non è aperta, quando è sera, quando si è lontani dall'Italia o quando il telefono non è in italiano. Sono
proprio le condizioni che i test non riproducono.

Da sistemare per prime, in quest'ordine:

1. **C1**: in background l'app non riceve più la posizione, quindi dopo tre ore il barometro tace e gli avvisi parlano di un altro posto dicendo «dove sei».
2. **C10**: la pioggia oraria è letta un'ora più tardi di quando cade: l'avviso «inizia verso le 15» può arrivare quando piove già dalle 14.
3. **H4**: «massima e minima di oggi» guardano solo dall'ora in corso in poi: la sera la massima è sbagliata ovunque.
4. **C6**: le allerte ufficiali spariscono in silenzio col telefono non in italiano o fuori dall'Italia, e l'app dice «coperto, nessuna allerta».

C10 e H4 sono regole sbagliate, con una correzione circoscritta. C1 chiede una scelta di prodotto (il permesso «Consenti sempre»), C6 un modo nuovo di abbinare le aree; per entrambi c'è un tampone immediato, descritto più sotto.

## 2. Difetti dimostrati

Dove non c'è scritto «già noto», non ho trovato il problema in `STATO.md`, `PIANO.md` o `docs/`.

Legenda della prova: **[test]** = prova rossa eseguita dalla coda Gradle; **[lettura]** = dimostrato seguendo il codice, più documentazione dove serve.

### P1

#### C1 — In background l'app non ha la posizione: dopo tre ore il barometro tace e gli avvisi parlano di un altro posto
- **Dove:** `core-sensor/src/main/AndroidManifest.xml:9-10` (solo `COARSE`/`FINE`) e `:28`, `:38` (servizi `specialUse`); `core-cycle/…/BackgroundCycle.kt:697-731`, `:279`, `:314`, `:333`, `:546`, `:646`; `core-cycle/…/PointResolver.kt:57`, `:77-88`; testo `core-strings/src/main/res/values-it/strings.xml:661` (e la gemella inglese).
- **Condizioni:** telefono in tasca, app non aperta da più di tre ore. È l'uso normale di un'app meteo.
- **Che cosa succede:** nessun manifest dichiara `ACCESS_BACKGROUND_LOCATION`. Da Android 10 un'app senza schermata visibile e senza servizio in primo piano di tipo `location` non riceve la posizione, anche se `checkSelfPermission` risponde «concesso» ([permessi](https://developer.android.com/develop/sensors-and-location/location/permissions), [limiti dei servizi](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start)). L'ultimo fix vale tre ore e in background non si rinnova mai. Poi:
  - **senza località salvate** il giro finisce in «nessuna posizione»: niente meteo, niente pioggia, niente allerte ufficiali, widget che invecchia;
  - **con località salvate** il giro passa alla prima della lista. Se lì piove, la notifica dice «Pioggia in arrivo — Inizia verso le 15:00 **dove sei**», ma è un'altra città. `AlertPolicy` non sa neanche che il punto è un ripiego;
  - **in entrambi i casi** `here` è falso e il nowcast del barometro, la funzione che distingue l'app, non viene calcolato né notificato;
  - **l'orologio** riceve un giro senza posizione e `WatchWeatherComposer.kt:33-36` toglie il meteo dal polso.
- **L'utente non può rimediare:** siccome il permesso non è dichiarato, Android non offre nemmeno «Consenti sempre». Nessun testo dell'app dice che serve.
- **Prova:** **[test]** `CriticaCicloTest`: dopo tre ore il punto del giro diventa la località salvata, o nessuno; `WatchPhoneTest.criticaC1d…`: al primo giro senza posizione parte un secondo invio con `posizione=null` e il meteo sparisce dal polso. Il testo «dove sei» è **[lettura]** (`AlertPolicy.kt:402-409`, `strings.xml:661`). La metà Android è **[lettura]** + documentazione: sul telefono si conferma lasciando l'app chiusa quattro ore e guardando la nota dell'ultimo giro in Diagnostica. Il test esistente `PointResolverTest` «un fix di più di tre ore non è più qui» conferma il passaggio alla località salvata.
- **Già noto?** Solo come voce di collaudo: `docs/orologio/PROVE-W6.md`, «Dalla review di W2», punto 4 («fix GPS in background senza `ACCESS_BACKGROUND_LOCATION`»), riferita ad «Aggiorna» dal polso e senza esito in `ESITI.md`. **È molto più grave di così:** non riguarda solo l'orologio, ma barometro, notifiche, allerte e widget.
- **Correzione:** dichiarare `ACCESS_BACKGROUND_LOCATION` e chiederlo a parte, dopo quello normale, spiegando il perché (oppure un tipo `location` per il servizio, che però parte solo con l'app visibile). In ogni caso, subito: il ripiego su una località salvata deve portare il suo nome nella notifica («a Firenze») e mai «dove sei»; senza permesso in background va detto in Home, in Diagnostica e nelle Notifiche; per il solo barometro si può accettare un fix più vecchio finché il riconoscimento attività dice che il telefono è rimasto fermo.

#### C10 — La pioggia oraria è letta un'ora più tardi di quando cade
- **Dove:** `core-cycle/…/PrecipitationTransitions.kt:49-67` (usata da `AlertPolicy.kt:386`), `core-weather/…/ShortRangeRainFusion.kt:131-134`, `feature-home/…/HomeDecisionChips.kt:177`, `:187-208`, `DailySummary`, testi di Aria.
- **Condizioni:** sempre, con Open-Meteo (la fonte principale).
- **Che cosa succede:** nella riga delle 16 Open-Meteo mette la pioggia caduta **fra le 15 e le 16** («preceding hour», [documentazione](https://open-meteo.com/en/docs)). L'app la tratta come pioggia che comincia alle 16. Lo sa già altrove: `OpenMeteoArchive` e `ProviderWindowPop` usano la convenzione giusta.
- **Che cosa vede l'utente:** esempio misurato, pioggia prevista solo fra le 14 e le 15.

  | Ora del giro | Che cosa decide l'app | Che cosa succede fuori |
  |---|---|---|
  | 13:40 | nessun avviso (la riga delle 15 è oltre i 75 minuti di anticipo) | piove fra venti minuti |
  | 14:20 | «Inizia verso le 15:00» | piove già da venti minuti |
  | 15:10 | «Smette verso le 16:00» | ha già smesso |

  In Home «Ombrello» parte un'ora tardi e la «finestra asciutta» comprende l'ora in cui piove. La fusione a breve, che prende la riga più vicina, sbaglia di circa mezz'ora. Se il radar vede già la pioggia vicina, l'episodio può avvisare prima; senza radar no.
- **Prova:** **[test]** `CriticaCicloTest` (la tabella) e `CriticaHomeTest` (chip: «asciutto» dichiarato fino a +3 h mentre piove da +2 h). `TransitionsAndSummaryTest` «l'inizio si vede dall'ora in corso…» fissa come giusto il comportamento sbagliato.
- **Già noto?** No come difetto. Il contratto giusto invece è scritto: `docs/weather-current-contract.md:69` («Hourly precipitation: … PRECEDING») e `docs/weather-shared-contract.md:102`. Il codice contraddice i documenti.
- **Correzione:** una sola funzione «intervallo coperto da questa riga» in `core-model`, che usi `AccumulationAnchor`, e farci passare transizioni, chip, riepilogo, Aria e fusione a breve. Nella fusione oraria salvare sempre la stessa convenzione (vedi C9).

#### H4 — «Massima e minima di oggi» guardano solo dall'ora in corso in poi
- **Dove:** `core-weather/…/ForecastFusion.kt:63` (tiene solo le ore `>= adesso − 1 h`, in pratica dall'ora in corso) più `core-model/…/Fusion.kt:182-192` (`todayRange`), `DailyAggregate.of`, `core-cycle/…/DailySummary.kt:26`.
- **Condizioni:** ogni giorno, dal pomeriggio in poi per la massima e dal mattino in poi per la minima.
- **Che cosa vede l'utente:** giornata da 33° di massima. Alle 21 la massima di oggi diventa 26°, cioè la temperatura delle 21. Allo stesso modo, dal mattino in poi la minima non è più quella dell'alba. Lo stesso numero sbagliato va su widget (`AppWidgetModel.kt:113`), orologio (`WatchWeatherComposer.kt:112`), testata (`HomeData.kt:659`), tessera e pagina giornaliera, Aria, cartolina condivisa e riepilogo giornaliero. Il riepilogo salva anche questa massima per il confronto «ieri/oggi» del giorno dopo (`BackgroundCycle.kt:524`): se l'orario scelto è serale, il confronto è falso.
- **Prova:** **[test]** `CriticaMeteoTest`: alle 21:05 `max=26.0` invece di 33 (H4); alle 18 la minima giornaliera è quella delle ore rimaste (il caso è verificato nel test chiamato «H3»). Nessun test esistente copre `todayRange`; il commento promette «minima e massima del giorno locale».
- **Già noto?** No. `docs/weather-widget-design-contract.md:23` dà anzi `todayRange` per «autorevole» sugli estremi del giorno.
- **Corollario (P3):** `ActivityWindows.kt:425-430` e `DayComparison.kt:18` contano su sei ore di passato (`past_hours=6`) che la fusione butta: la scheda delle attività può dire «previsione non disponibile» invece di «per oggi è finita».
- **Correzione:** tenere nell'istantanea fusa tutte le ore dalla mezzanotte locale del posto (e chiederle: `past_hours` non basta la sera, serve `past_days=1` o i valori giornalieri del fornitore), poi filtrare «da adesso» solo dove si disegna il futuro.

#### C6 — Allerte ufficiali perse in silenzio, o prese dalla regione sbagliata
- **Dove:** `core-weather/…/OfficialAlerts.kt:105-131`, `:411-418`; `core-cycle/…/BackgroundCycle.kt:114` (`Geocoder` nella lingua del telefono).
- **Condizioni:** Meteoalarm è abbinato **confrontando i nomi**. Il nome del posto arriva dal geocoder nella lingua del telefono, quello dell'allerta nella lingua (e nella divisione) del servizio nazionale. Se non combaciano, l'allerta è scartata ma l'esito resta `COVERED`.
- **Che cosa vede l'utente:** nessun avviso in Home, nessuna notifica (per chi l'ha accesa: di serie è spenta), e orologio e Aria che dicono «nessuna allerta» come fatto accertato.
- **Prova:** **[test]** `CriticaMeteoTest` C6 e C6b. In più ho scaricato i feed veri il 21/12/2026 e applicato la stessa regola ai nomi che il geocoder dà di solito:

  | Dove, con che telefono | Allerte nel feed | Trovate |
  |---|---|---|
  | Firenze, telefono in italiano | Toscana | sì |
  | Firenze, telefono in inglese («Tuscany») | Toscana | **nessuna** |
  | Palermo, telefono in inglese («Sicily») | Sicilia (4) | **nessuna** |
  | Atene, Corfù, Mykonos | «Attiki», «Ionion Islands», «Kyklades» | **nessuna** |
  | Bilbao, telefono in italiano («Biscaglia») | «Bizkaia litoral» (6) | **nessuna** |
  | Santander, telefono in spagnolo | «Litoral cántabro» (5) | **nessuna** |
  | Füssen, telefono in tedesco («Landkreis Ostallgäu») | «Kreis Ostallgäu» (10) | **nessuna** |
  | Venezia, telefono in italiano | Veneto | sì, **più quelle del Friuli Venezia Giulia** |

  I nomi del geocoder sono quelli attesi, non letti da un telefono; la regola e i nomi dei feed sono quelli veri. Solo Svizzera e Slovenia (e in parte la Francia) hanno i poligoni, che l'app usa bene.
- **Già noto?** No. In `STATO.md` (W0, W5) sono registrati il 406 del feed e i nomi degli *eventi* esteri, non l'abbinamento delle aree.
- **Correzione:** ogni voce del feed porta un codice `EMMA_ID` (p.es. `IT018`). Usare quello, con i confini delle aree pubblicati da Meteoalarm inclusi nell'app. Subito, come tampone: chiedere al geocoder anche il nome nella lingua del paese; pretendere che tutte le parole del nome *di regione* combacino, non quelle del comune; e quando nessun nome del feed è riconoscibile dichiarare `UNKNOWN`, mai `COVERED`.

### P2

#### R1 — Radar aperto senza rete: resta «radar…» per sempre; ripreso dopo ore: mostra fotogrammi vecchi
- **Dove:** `feature-radar/…/RadarScreen.kt:470-478`: i fotogrammi si caricano una volta sola, e un errore diventa `null` in silenzio.
- **Che cosa vede l'utente:** (a) apre il radar in ascensore, la rete torna, il radar no: nessun errore, nessun «Riprova», bisogna uscire e rientrare. (b) Lascia il radar aperto, torna dopo tre ore: la scala dice «adesso» su fotogrammi di tre ore prima, che RainViewer ha già tolto (tiene due ore, [documentazione](https://www.rainviewer.com/api/weather-maps-api.html)).
- **Prova:** **[test]** `RadarScreenUiTest.criticaR1…`: un solo caricamento in dieci minuti con la rete tornata, uno solo dopo tre ore in sfondo.
- **Correzione:** stato esplicito errore + «Riprova», ricarico alla ripresa e ogni dieci minuti con lo schermo visibile. Lo stile della mappa ha già il suo «Riprova»: basta estenderlo.

#### H2 — Alba e tramonto sbagliati lontano da Greenwich
- **Dove:** `core-model/…/Moon.kt:87-107` (`SunTimes.forDay` cerca nella giornata **UTC**); usato da `WidgetTiles.kt` (tessera Sole), `SunCalendar.year` (`Moon.kt:155-171`), `DailyAggregate.kt:56`, `AirAndSkyTools.kt:80-84`, `Celestial.kt:80`.
- **Condizioni:** una località salvata, o un viaggio, in Giappone, Australia, costa ovest americana; in estate anche New York.
- **Che cosa vede l'utente:** il tramonto viene prima dell'alba, perché uno dei due è del giorno sbagliato. In Asia e Oceania l'alba è quella di domani, in America il tramonto è quello di ieri. La durata del giorno manca e la curva dell'anno resta vuota.
- **Prova:** **[test]** `CriticaMeteoTest` H2, per il 15 giugno:

  | Posto | Alba data | Tramonto dato | Giorni dell'anno senza durata |
  |---|---|---|---|
  | Tokyo | 16/06 04:25 | 15/06 18:58 | 365 |
  | Sydney | 16/06 06:58 | 15/06 16:53 | 365 |
  | Los Angeles | 15/06 05:41 | 14/06 20:05 | 365 |
  | New York | 15/06 05:24 | 14/06 20:28 | 94 |
  | Roma | giusta | giusto | 0 |

  Esiste già un test su New York, ma non se ne accorge.
- **Correzione:** cercare nelle 24 ore della giornata **locale** del posto (mezzanotte nel suo fuso, o mezzogiorno solare ± 12 h).

#### C14 — Il widget preferisce una posizione vecchissima alla località salvata fresca
- **Dove:** `feature-appwidget/…/FluidWeatherAppWidget.kt:80-99`. L'istantanea GPS vince a qualunque età (fino a sette giorni).
- **Condizioni:** conseguenza diretta di C1, oppure permesso tolto: il ciclo aggiorna la località salvata ogni ora, il widget resta su «qui» di ieri.
- **Prova:** **[test]** `CriticaWidgetTest`: con una posizione di 48 ore fa e una località appena aggiornata, vince la prima.
- **Già noto?** In parte: `docs/weather-f6-widget-contract.md` prescrive «GPS prima scelta», ma non dice che vale anche per un GPS vecchio di giorni.
- **Correzione:** stessa regola del ciclo (`PointResolver`): GPS se fresco, altrimenti la località che il ciclo sta aggiornando, con il suo nome.

#### C2 — Gli archivi non vengono mai potati finché il riepilogo giornaliero è spento, cioè di serie
- **Dove:** `core-cycle/…/BackgroundCycle.kt:491` (`if (trigger == CycleTrigger.DAILY_SUMMARY) pruneArchives(…)`), `:581-596`; il riepilogo è spento di serie (`core-model/…/Notifications.kt`), e la sua sveglia viene cancellata.
- **Che cosa succede:** campioni di pressione, verdetti, verifiche e apprendimento, **con le coordinate**, crescono per sempre. Il codice stesso stima ~8.600 righe al giorno in modalità massima per trenta giorni (`PressureRepository.kt:52-59`): senza potatura sono milioni di righe e centinaia di MB l'anno, e le letture di Home e nowcast rallentano. È anche una promessa di conservazione non mantenuta (30, 60, 180 giorni, 2 anni).
- **Prova:** **[lettura]**: `pruneArchives` ha un solo chiamante.
- **Già noto?** No: `PIANO.md:46` dà la potatura per funzionante («`DailySummaryReceiver` esegue ciclo + potatura Room»).
- **Correzione:** potare in un giro qualsiasi se sono passate 24 ore dall'ultima potatura (data nel registro del ciclo).

#### C13 — Un luogo comune Pampa selezionato si perde alla prima sincronizzazione
- **Dove:** `app/…/account/PampaPlacesBridge.kt:56-63` assegna id **negativi**; `FluidWeatherSyncService.kt:2967` accetta solo `it > 0L` e ne genera uno nuovo; `AppGraph.kt:838` `resetToGpsIfMissing`.
- **Che cosa vede l'utente:** aggiunge «Casa» dai luoghi Pampa, la seleziona; al primo sync la Home salta da sola alla posizione GPS e la previsione già scaricata per quel posto resta orfana.
- **Prova:** **[test]** `FluidWeatherSyncServiceTest.criticaC13…`: dopo il primo giro l'id passa da `-27677101141097583` a `100000000000`.
- **Correzione:** accettare `it != 0L` (o distinguere GPS con la sua chiave), e aggiungere il caso ai test di sync.

#### B1 — Una ritaratura fatta senza rete viene buttata da «Riprova la stima»
- **Dove:** `core-sensor/…/Calibration.kt:293-308`; chiamanti `EngineAccuracyScreen.kt:305` e `FluidWeatherApp.kt:206`.
- **Condizioni:** esiste già una taratura, l'utente ne rifà una (dieci minuti fermo) senza rete.
- **Che cosa succede:** la raffica resta «in sospeso» e l'app invita a riprovare. Al tocco, o al riavvio, la funzione vede che una taratura esiste, conclude che «qualcuno ha tarato nel frattempo» e cancella la raffica nuova. Dieci minuti persi, resta la taratura vecchia, nessun messaggio. Il commento dice che la chiama anche il ciclo in background: non è così.
- **Prova:** **[test]** `CriticaTaraturaTest`: raffica buona in archivio e riferimento disponibile, ma la riprova non lo chiede neanche (0 richieste), lascia lo scarto vecchio di sei mesi e svuota la raffica in sospeso.
- **Correzione:** scartare la raffica solo se la taratura salvata è **più recente** della raffica.

#### C9 — Fonti che dicono la stessa cosa vengono fuse sfasate di un'ora
- **Dove:** `core-weather/…/ForecastFusion.kt:148-181`: l'ancoraggio è rispettato solo se la durata supera un'ora (`:162`).
- **Che cosa succede:** MET Norway (riga 14 = 14–15) e Open-Meteo (riga 14 = 13–14) concordi su un'ora di pioggia intensa diventano due ore di pioggia a metà (nella prova: 4 mm in un'ora → 1,88 + 2,12 mm su due). `ForecastVerifier` giudica MET Norway con un'ora di spostamento e quindi ne abbassa il peso.
- **Prova:** **[test]** `CriticaMeteoTest` C9.
- **Correzione:** normalizzare all'ingresso di ogni client a una convenzione sola. Va insieme a C10.

#### L1 — Il permesso della posizione è chiesto in un modo che Android può ignorare
- **Dove:** `feature-settings/…/OnboardingScreen.kt:225`, `:230`, `:311`; `DiagnosticsScreen.kt:141-151`.
- **Che cosa succede:** si chiede solo `ACCESS_FINE_LOCATION`. Da Android 12 la richiesta va fatta insieme a `COARSE`: chiesta da sola «il sistema la ignora su alcune versioni di Android 12» ([documentazione](https://developer.android.com/develop/sensors-and-location/location/permissions/runtime)). Inoltre chi sceglie «posizione approssimativa» ritrova il pulsante «Consenti la posizione» come se non avesse concesso niente. In Diagnostica, dopo un rifiuto definitivo, il tasto non fa nulla.
- **Prova:** **[lettura]** + documentazione. `OnboardingFlowTest.kt:145` verifica proprio che si chieda solo `FINE`.
- **Correzione:** `RequestMultiplePermissions(FINE, COARSE)`, concesso = uno dei due, con invito facoltativo alla posizione precisa; dopo un rifiuto definitivo aprire le impostazioni dell'app.

#### A1 — Aria risponde per la città sbagliata quando un nome ne contiene un altro
- **Dove:** `core-ai/…/data/PlaceResolver.kt:92-93`: confronto `contains` nei due versi prima della ricerca vera.
- **Che cosa vede l'utente:** con «Milano» salvata, chiede di «Milano Marittima» e riceve il meteo di Milano (con «Roma» salvata, «Romagnano» dà Roma).
- **Prova:** **[test]** `CriticaAriaTest` A1: con «Milano» salvata, «Milano Marittima» si risolve in Milano, Lombardia.
- **Correzione:** togliere il verso `needle.contains(nome)`; per l'altro, confronto a parole intere e solo se la corrispondenza è unica.

#### A2 — Aria dà orari nel fuso del telefono per posti lontani
- **Dove:** `SunTool`, `MoonTool`, `AirQualityTool`, `OfficialAlertsTool`, `ProviderComparisonTool`, `ComparePlacesTool` non passano da `ToolContext.atPlace` (`core-ai/…/tools/Tools.kt:270`), che gli altri strumenti usano.
- **Che cosa vede l'utente:** chi chiede a che ora sorge il sole in un posto lontano riceve l'ora italiana, senza avviso; con H2 può essere anche il giorno sbagliato.
- **Prova:** **[test]** `CriticaAriaTest` A2. Alla domanda sul sole di Tokyo lo strumento risponde «alba / tramonto: 21:25 / 11:58 … durata del giorno: -9 h -26 min». Gli orari veri sono 04:25 e 18:58.
- **Correzione:** applicare `atPlace` nella classe base, non strumento per strumento.

#### H1 — Testata della Home: «oggi» nel fuso del telefono
- **Dove:** `feature-home/…/HomeData.kt:659` chiama `todayRange` senza fuso; widget e orologio passano quello del posto.
- **Che cosa vede l'utente:** guardando Tokyo da Firenze, la testata e la tessera della stessa schermata danno massime diverse.
- **Prova:** **[lettura]**. **Correzione:** passare il fuso del posto e togliere il valore predefinito da `todayRange`, così il compilatore lo pretende.

### P3

| Id | Dove | Che cosa succede | Correzione |
|---|---|---|---|
| H3 | `feature-home/…/WidgetTiles.kt:411-428` | Dopo mezzanotte, finché in Home resta la previsione scaricata prima, la prima riga della tessera giornaliera è **ieri**, con una sola ora. **[test]** `CriticaHomeTest` | Scartare i giorni prima di oggi |
| C12 | `NotificationDelivery` (nessun `setTimeoutAfter` in tutta l'app) | Un'allerta scaduta o «pioggia in arrivo» di ore fa resta in tendina finché non passa un altro giro | `setTimeoutAfter` alla scadenza dell'evento |
| H5 | `feature-home/…/HomeData.kt:461-468` | Le allerte scadute restano in Home aperta finché non si ricarica, e finiscono nella cartolina condivisa | Filtrare per scadenza a ogni minuto e alla condivisione |
| H6 | `feature-home/…/LocationPane.kt:91-122` | Ricerca città senza rete o senza risultati: schermata vuota, nessun messaggio | Distinguere «nessun risultato» da «rete assente» |
| H7 | `feature-home/…/pages/PageKit.kt:78` (`zone()`), `DetailsPage.kt:48`, `HomeScreen.kt:1410` | **Già noto** (`docs/fase8/ESITI.md`, rilievo 6: «fusi diversi tra dispositivo e città»), ancora aperto. Orari nel fuso del telefono, mentre la tessera usa quello del posto | Fuso del posto ovunque |
| L2 | `app/…/navigation/FluidWeatherNavHost.kt:285-289`, `:802` | «Rivedi introduzione»: alla fine apre una seconda Home sopra Impostazioni e riavvia la taratura di dieci minuti | Tornare indietro, senza ritarare |
| L3 | `FluidWeatherNavHost.kt:236-238` | Collegamenti a Radar e Impostazioni: più tocchi impilano più copie, e saltano l'introduzione se non è finita | `launchSingleTop` e controllo dell'introduzione |
| L4 | `feature-settings/…/DataPrivacyScreen.kt:544` | Se la cancellazione fallisce, l'errore è inghiottito: l'utente crede di aver cancellato | Mostrare esito e «Riprova» |
| R2 | `RadarScreen`, `FluidWeatherNavHost.kt:353-354` | Alla rotazione il radar perde punto, zoom e istante; i fogli Classifica e Segnalazione si chiudono | `rememberSaveable` |
| N1 | `feature-report/…/ReportScreen.kt:165-195` | Segnalazione inviata mentre c'è ancora scritto «cerco la posizione»: salvata senza posizione, senza dirlo | Attendere il fix (con un tetto) o avvisare |
| C5 | `BackgroundCycle.kt:507-518` | Riepilogo e orari delle notifiche nel fuso del telefono anche quando il giro è su un posto lontano | Fuso del punto del giro |
| C11 | `core-weather/…/UrlCache.kt` | Le risposte scadute non vengono mai cancellate: ogni coordinata nuova lascia file | Potatura per età e tetto di spazio |
| PRIV1 | `BackgroundCycle.kt:114`, `HomeData.kt:719`, `ReportScreen.kt:441` | I testi (`strings.xml:249`, `:763`) promettono coordinate arrotondate a cento metri, ma il geocoder di sistema riceve quelle piene | Arrotondare anche lì, come fanno già i client meteo |
| NUM1 | `core-strings/…/UnitFormatter.kt:156-160` | Fra −0,5° e 0° Home e widget scrivono «-0°» (l'orologio «0°»); idem «−0,0». **[test]** `CriticaAriaTest` NUM1: −0,3 → «-0 °C» | Sommare `0.0` dopo l'arrotondamento |
| TIME1 | `core-strings/…/TimeFormats.kt:88` | **Già noto** come scelta del 02/09/2026, scritta nel codice. L'app ignora l'interruttore 12/24 ore del telefono e segue la lingua (inglese USA → sempre am/pm) | `DateFormat.is24HourFormat` |
| A4 | `core-ai/…/tools/Tools.kt:206` | **Già noto** (`PIANO.md:178` lo elenca fra le scritture). Chiedere lo **stato** della taratura pretende una conferma, perché lo strumento è marcato come scrittura | Separare lettura e avvio |
| A6 | `WeatherActionExecutor.kt:89-120` | Osservazione registrata da Aria in background: senza posizione, col nome della località selezionata | Rifiutare o dichiararlo |

## 3. Sospetti

Non li ho dimostrati: per ognuno, che cosa serve per deciderli.

- **S1 · Taratura che non arriva mai in fondo** (`nowcast/…/CalibrationSegments`). Un tratto utile deve restare entro 8 m di quota dal **primo** campione, con un fix GPS ogni 45 s, e servono 300 s utili. Il rumore verticale del GPS, soprattutto al chiuso, può spezzare i tratti di un telefono fermo. Misurato con quote simulate, telefono fermo e raffica di 600 s: con rumore verticale di 3 m non fallisce mai (0 su 400), con 5 m quasi mai (3), con 8 m il 7,5% delle volte, con 12 m il 38%. Per decidere: dieci minuti di quote reali registrate in casa e all'aperto.
- **S2 · Aria «apre» una schermata che non si apre** (`WeatherToolHostProvider.kt:516-523`, `AppTools.kt:46-50`). `startActivity` parte da un `ContentProvider` con FluidWeather in background; da Android 10 il sistema lo blocca ([documentazione](https://developer.android.com/guide/components/activities/background-starts)) senza eccezione, e lo strumento risponde comunque «fatto». Forse l'app chiamante in primo piano trasferisce il permesso. Per decidere: provarlo da PampAI su Android 14–16.
- **S3 · Trasferimento a un telefono nuovo** (`app/…/AndroidManifest.xml:15`, `wear/…:14`). `allowBackup="false"` da Android 12 non esclude il trasferimento diretto fra dispositivi su tutti i produttori ([documentazione](https://developer.android.com/about/versions/12/behavior-changes-12)); mancano `dataExtractionRules`. Potrebbero passare database, posizioni e token di stato, con una chiave Keystore che invece non passa. Per decidere: un trasferimento vero, oppure aggiungere le regole e chiudere il dubbio.
- **S4 · Schermata d'avvio bloccata se lo Store c'è ma non risponde** (`MainActivity.kt:253-257`). Se `refreshStateStrict` resta inconcludente, il cancello sui dati non si apre. Per decidere: Store installato e disabilitato, o ucciso dal gestore batteria.
- **S5 · «Segui la pioggia» e servizio di sorveglianza avviati da background** (`Surveillance.kt:107-122`). Senza esenzione batteria Android 12+ rifiuta l'avvio; il commento lo dichiara, l'utente no. Per decidere: `adb` con app in standby.
- **S6 · Radar nel testo di Aria e nel riepilogo.** `WeatherBriefService` concede 2,5 s al radar anche in background, e se scadono scrive «non disponibile» sopra una lettura buona di pochi minuti prima. La lettura in cache richiede coordinate identiche: basta un fix spostato di qualche metro. Per decidere: log dei giri su rete mobile lenta.
- **S7 · Riepilogo del giorno saltato** se il giro delle sette fallisce (rete assente): non ho trovato un secondo tentativo nella stessa giornata. Per decidere: test del ciclo con rete che torna dopo dieci minuti.
- **S8 · Momenti e freschezza.** `RoutineWindowEvaluator` pretende dati di al massimo un'ora, ma con batteria bassa la cadenza arriva a 75 minuti: alcuni avvisi «prima di uscire» possono non partire mai. Per decidere: test con cadenza al massimo.
- **S9 · Solo un fornitore scelto.** Con `onlyProviderId` condizione e vento non hanno ripiego (`ForecastFusion.kt:118-133`): se quel fornitore non dà il codice del tempo, icona e cielo restano vuoti. In più la scelta si sincronizza ma le chiavi API no: sul secondo telefono il fornitore scelto può non funzionare. Per decidere: due dispositivi, fornitore a chiave.
- **S10 · Cambio di account.** Passando da A a B si cancellano anche luoghi e osservazioni aggiunti da disconnessi, senza un avviso. È coerente con l'isolamento dei dati, ma l'utente non lo sa. Per decidere: è una scelta di prodotto.
- **S11 · `meteo_agenda`** lavora in serie fino a otto luoghi contro un tetto di 30 s: con cache fredda può scadere sempre. Per decidere: misurarlo con rete a 500 ms.
- **S12 · Dopo una cancellazione da remoto con la Home in vista** (`HomeData.kt:498-513`) lo schermo resta vuoto finché non si tira per aggiornare o non passa un giro. Dalle Impostazioni non succede, perché la Home viene ricreata al ritorno. Per decidere: una prova con wipe dallo Store.
- **S13 · Conferme rimaste aperte in PampAI.** Dopo un cambio di account o una cancellazione, una conferma mai consumata blocca la stessa azione finché il processo vive (`WeatherToolHostProvider.kt:100-190`). È una chiusura prudente voluta e commentata; il costo è un'azione che fallisce senza spiegazione.
- **S14 · Orologio di sistema spostato indietro:** `NowcastHistoryStore.record` smette di registrare finché l'ora non supera l'ultima riga. Raro, si ripara da solo.

## 4. Miglioramenti

- **Una sola fonte per «dove sono e con che età»**, usata da ciclo, widget, orologio, Aria e Home. C1, C14, C5 e parte di A6 nascono da cinque risposte diverse alla stessa domanda. Una notifica dovrebbe portare con sé il posto di cui parla.
- **Un tipo per l'intervallo di un'ora** (inizio, fine) al posto del solo `timestampMillis`: C9 e C10 diventerebbero impossibili da scrivere.
- **Togliere i valori predefiniti `ZoneId.systemDefault()`** dalle funzioni di dominio: H1, H7, A2 e C5 li troverebbe il compilatore.
- **Prova di sera e prova lontana.** Una sola istantanea di prova, vista alle 21 e da Tokyo, passata a Home, widget, orologio, Aria e riepilogo con la richiesta che dicano lo stesso numero. Avrebbe preso H1, H2, H4 e H7.
- **Prove delle allerte con pezzi di feed veri** di cinque paesi e nomi del geocoder in due lingue.
- **Stato «posizione in background» in Diagnostica**, con età dell'ultimo fix e posto usato dall'ultimo giro: oggi C1 non si vede da nessuna parte.
- **Copie dei file CSV e diagnostica**: dichiarare quante righe ci sono negli archivi, così C2 si sarebbe notato.

**Prove che oggi passerebbero anche col codice rotto, o che lo fissano:** `TransitionsAndSummaryTest` (C10), `OnboardingFlowTest.kt:145` (L1), `PointResolverTest` (conferma il ripiego di C1 senza guardare che cosa dice la notifica). **Senza nessuna prova:** `todayRange`, alba e tramonto fuori da Europa e New York, id negativi nella sincronizzazione, ritaratura offline con taratura esistente, ricarico dei fotogrammi radar, «-0°», allerte con telefono in un'altra lingua, potatura con riepilogo spento.

**Scelte di prodotto con un costo che forse non è stato visto**
- In primo piano tutte le notifiche, comprese le allerte ufficiali, diventano un banner di nove secondi e risultano consegnate: chi ha l'app aperta sul tavolo non le ritrova più. Per le allerte ufficiali conviene lasciarle anche in tendina.
- La complicazione, la ghiera, l'invio senza impronta e «si riparte dal GPS» non hanno mostrato effetti collaterali. Con C1, però, «si riparte dal GPS» dopo un arresto forzato significa ripartire senza posizione finché l'app non viene aperta.

**Una contraddizione da chiarire, non un difetto dimostrato: in produzione gira il modello v3, non il v2.** Il mandato di questa review e la decisione D-07 (`STATO.md:59`, `PIANO.md:241`) dicono «v2 in produzione, invariato durante la migrazione». Ma `AppGraph.kt:331` costruisce `NowcastEngine.v3(analogPolicy = OFF)` dal commit `b2bef6b` dell'8/12/2026, un giorno dopo la decisione. La riga «Ondata 0» di `STATO.md` lo registra come «allineamento motore v3», senza dire che supera D-07. Il codice è coerente (versione, ricalibrazione e classifica sono tutte v3), quindi non ho trovato un guasto. Serve però che Alessio confermi quale modello vuole, e poi che la decisione scritta e il codice dicano la stessa cosa.

## 5. Che cosa ha retto

Letto cercando di romperlo, e non si è rotto:

1. **Avvio e vita dell'app:** migrazioni Room 6→10 (solo aggiunte), preferenze corrotte che ripartono da vuote, collegamento profondo consumato una sola volta, ripresa a processo morto, ordine fra recupero e apertura dei dati.
2. **Dati meteo:** richieste contemporanee riunite in una, `ETag`/304 (corpo troncato e validatore vecchio compresi), scritture atomiche, un giro vuoto non cancella dati buoni, `Retry-After` e limiti, età del dato presa dallo scaricamento vero, chiavi mai nei log.
3. **Posti:** ricerca con risposte in ritardo, id sintetici mai riusati, fuso riempito dopo, luogo cancellato mentre è in uso.
4. **Lavoro in background:** catena degli allarmi in modalità massima, riarmo dopo riavvio e aggiornamento, mutua esclusione fra giri, tetti di tempo.
5. **Notifiche:** isteresi degli episodi di pioggia, «Posticipa» durante un giro, consegna fallita che non consuma il registro, doppioni, aggiornamento, escalation e revoca CAP (dato l'abbinamento giusto dell'area), «Segui la pioggia» dopo la morte del processo, momenti a cavallo di mezzanotte.
6. **Barometro e previsione a breve:** mediana e scarti, salti d'orologio, gradini di quota, cancello del filtro, marea, impronta degli alberi, correzione appresa solo se migliora, silenzio sotto le tredici ore di dati, giudice della verità senza vantaggio per il barometro.
7. **Radar:** ritmo delle tessere e budget dopo un 429, zoom massimo, coerenza fra cursore e fotogramma, sonda che tace invece di inventare, stile mappa fallito con «Riprova».
8. **Widget:** aggiornamenti riuniti, cancellazione con ritentativi, verdetto vecchio nascosto dopo mezz'ora, riquadro rapido, tocchi distinti per widget.
9. **Aria:** conferma legata al bersaglio e all'account, coordinate validate, pagina calcolata al momento dell'invio, consenso ripreso, bozza orfana rilasciata, errori senza dati interni.
10. **Account, sincronizzazione, backup, cancellazione:** passaggio A→B e A→B→A, risposta persa dopo l'invio, disco pieno a metà, morte del processo in ogni finestra del ripristino, token di un altro account, eliminazioni che non risorgono, cancellazione sotto `NonCancellable` con segno durevole.
11. **Orologio:** impronta e ritiro, archivio a generazioni, limiti dei messaggi, scadenze, richieste ripetute, cancellazione con orologio lontano.
12. **Sicurezza e privacy:** ogni componente esportato ha permesso o verifica del chiamante, `PendingIntent` immutabili, chiavi nel vault, rapporto diagnostico senza dati personali, cartolina condivisa senza coordinate GPS. Nessun segreto trovato nel repository.
13. **Concorrenza:** annullamento sempre rilanciato nei punti che contano, nessuna lettura bloccante del disco sul thread principale fra quelle seguite.
14. **Versione finale:** nessun accesso per nome a risorse o classi, regole keep coerenti con ciò che usa la riflessione. Verificato leggendo, non costruendo il pacchetto finale.

## 6. Copertura

**Letti per intero o quasi:** `core-cycle`, `core-sensor`, `core-weather`, `core-data`, `core-ai`, `nowcast`, `feature-radar`, `feature-report`, `feature-benchmark`, `feature-home`, `feature-assistant`, `feature-settings`, `feature-appwidget`, `wear-contract`, `wear`, e di `app` avvio, grafo, navigazione, account, orologio e ponte IA.

**Solo in parte:**
- `core-model` e `core-strings`: le parti chiamate dai flussi seguiti; i testi solo a campione.
- `core-ui`: quasi solo collegamenti profondi, accesso in background e calcoli celesti; il resto è grafica.
- `feature-home` e `feature-settings`: non letti disposizione a due pannelli del Laboratorio, Aspetto e Vibrazioni.
- `testbench` (13.377 righe): solo struttura, perché non finisce nell'app.
- `engine/`: letto solo per verificare l'uso delle API (navigazione, rete, sincronizzazione).

**Non fatto:** nessuna prova su telefono, tablet, orologio o emulatore; nessuna costruzione del pacchetto finale; regressione completa non rilanciata, come richiesto. Restano quindi da vedere su un dispositivo la metà Android di C1 e L1 e i sospetti S2, S3 e S5.

**Prove eseguite** (tre lanci mirati dalla coda Gradle, `fw-critica-funzionamento-prove-1`, `-2` e `-3`; log in `build/critica/prove-1.log`, `prove-2.log`, `prove-3.log`). Venti prove temporanee: diciannove rosse, ognuna controllata perché fallisse per il motivo descritto, e una che misura soltanto (S1).

| Classe | Prove | Rilievi |
|---|---|---|
| `CriticaMeteoTest` (core-weather) | 6 rosse | H4 (due), H2, C9, C6, C6b |
| `CriticaCicloTest` (core-cycle) | 2 rosse | C10, C1 |
| `CriticaHomeTest` (feature-home) | 2 rosse | C10, H3 |
| `CriticaWidgetTest` (feature-appwidget) | 1 rossa | C14 |
| `RadarScreenUiTest` (feature-radar) | 2 rosse | R1 |
| `CriticaAriaTest` (core-ai) | 3 rosse | A1, A2, NUM1 |
| `CriticaTaraturaTest` (app) | 1 rossa | B1 |
| `FluidWeatherSyncServiceTest` (app) | 1 rossa | C13 |
| `WatchPhoneTest` (app) | 1 rossa | C1, lato orologio |
| `CriticaSegmentiTest` (nowcast) | 1 misura | S1 |

Al primo lancio due classi non compilavano e al secondo la prova dell'orologio falliva per un errore della prova stessa: le ho corrette e rilanciate, i numeri qui sopra sono quelli finali. Tutti gli altri rilievi sono **[lettura]**: C2, L1, H1 e le righe P3 senza etichetta.
