# Fase 8 · Collaudo del 10 dicembre 2026

**Finestre concluse, non ripetere senza un nuovo via.** Il rapporto del PC riguarda
`3bdd75a` con engine R37 `c88891c6`, pacchetto `dev.pampa.fluidweather.debug`,
APK di 87.599.691 byte, SHA-256 `ee5764cf19af4b1e80c882045213ab0f43d63d5ec78c41a43ee813ea20fd4c8e`.
Non include la correzione del radar `62f5834`. Il [copione](COPIONE-TAB-S9.md) riporta i vincoli di privacy.

## Prove completate

- **Galaxy S25, blocco T:** onboarding, letture e storia del barometro, gesti radar, apertura
  Precipitazioni dalla tile, testo al 200%. Posizione negata, località di prova Bologna.
- **Tab S9, blocco A:** cielo AGSL, vetro, scorrimento delle ore e ritorno al presente,
  pan e zoom senza rotazione, apertura radar sul posto salvato, passaggio foglio ↔ due pannelli.
- **Tab S9, blocco B:** reinstallazione, tile, quattro schede del Laboratorio e chiusura del
  dettaglio disattivato. A 200% resta un taglio su «Aggiungi un momento».
- **Emulatore tablet API 35** (API 33 assente): cielo, GPS simulato, radar offline e «Riprova».
  Solo SwiftShader rifiuta due shader del vetro; sui dispositivi reali compilano.
- **Ripristino:** il PC conferma la rilettura dopo ogni blocco, impostazioni e pacchetti come
  prima, debug disinstallato e app personale invariata. Nessun crash o ANR nei log filtrati.
  Sette clip del README ispezionate sul PC (tre telefono, quattro tablet); non pubblicate.

## Rilievi da distinguere dalle prove superate

1. **Home:** sullo stesso posto, gradi diversi fra testata grande e compatta. La prima
   legge l'ora fusa più vicina, la seconda il riepilogo corrente. I pin del radar ricevono
   una lettura indipendente, non sono il riferimento per validare la Home.
2. **Località:** dopo arresto forzato si torna al GPS, sconosciuto a permesso negato.
   È la [politica di sessione](../weather-startup-diagnosis.md) di `SelectedPlaceStore`,
   non una cancellazione della città salvata. Cambiarla richiede una scelta di prodotto.
3. **Radar:** la pressione lunga apre la sonda ma la lettura risulta indisponibile anche
   sul presente. HTTP 429 visto su entrambi i dispositivi e sull'emulatore. Da verificare
   separatamente sonda, conteggio richieste dopo `62f5834`, lampi di tessere e timeline.
4. **Barometro:** con posizione negata la taratura suggerisce un guasto di rete; controllare
   interruzione, titolo della serie quando la marea non è sottratta e incertezza con due punti.
   Tendenze diverse fra servizi e sensore non dimostrano, da sole, un errore.
5. **Accessibilità:** impostare solo la lingua araba dell'app non ha prodotto RTL sui due
   dispositivi. La build include solo IT ed EN (`localeFilters`); per verificare il layout
   specchiato nelle prove Compose si imposta la direzione esplicitamente. Controllare anche
   il taglio al 200% e l'ora troncata nella tile stretta sull'emulatore.
6. **Interfaccia:** sovrapposizioni di barra e intestazione, spazi della tabella oraria,
   pioggia «Asciutto, 0%» senza dati, testo telefono sul tablet. Sull'emulatore: asse in pollici,
   orari su due righe e fusi diversi tra dispositivo e città.

## Prestazioni

Misure del PC in debug, 60 secondi per schermata. Non confondere il dato legacy con la
percentuale principale di fotogrammi irregolari; non è stata isolata la causa dei rallentamenti.

| Schermata | Fotogrammi | Irregolari | Legacy | p50 / p90 / p99 (ms) |
|---|---:|---:|---:|---:|
| S25 Home | 3.367 | 42,8% | 0,18% | 18 / 20 / 23 |
| S25 radar | 4.410 | 1,07% | 2,34% | 8 / 14 / 24 |
| Tab S9 Home | 3.794 | 19,1% | 80,8% | 25 / 36 / 40 |
| Tab S9 radar | 4.102 | 1,15% | 59,5% | 12 / 17 / 34 |

Stato termico 0 dopo 10 minuti di Home su entrambi. Da approfondire il costo della Home.

## Non verificato

Widget nel launcher (gruppi indistinguibili, emulatore occupato), TalkBack effettivo, DeX e
split-screen, livelli OWM e vibrazione sul tablet, schede di Aria e passaggio a PampAI
senza la controparte debug, taratura completa senza posizione. Non usare l'app personale
per colmare questi punti. Le prove del 10 dicembre non autorizzano altri accessi.

## Correzioni dell'11 dicembre sulla VM

- **Home:** testata estesa, compatta, cielo e contesto di Aria usano la stessa temperatura e
  condizione. Il riepilogo è valido solo per la località e il punto in scena. Al cambio GPS
  non si porta dietro la pioggia del punto precedente. Alla scadenza del dato corrente si
  ricalcola l'ora di previsione più vicina per ciascun valore mancante, senza alterare i dati
  del sensore. I pin del radar restano indipendenti.
- **Pressione:** la dicitura segue la correzione di marea realmente applicata. Il testo sulla
  taratura non presume che il sensore sia ancora da tarare né che la rete sia assente.
  Quando l'incertezza positiva del filtro si arrotonderebbe a zero si indica un limite
  nell'unità scelta (per esempio `<0,1 hPa`). Nessuna modifica alle stime o alla taratura.
- **Limiti:** non abbiamo ripetuto i blocchi T/A/B. Restano da verificare la taratura interrotta,
  la sonda e le richieste radar, le prestazioni, i difetti visivi e le prove saltate.

**Verifica VM:** `fw-f8-home-pressure-final` superato. I risultati XML dei 18 moduli contano
2.091 test, nessun errore, fallimento o test saltato. Gradle ha riutilizzato i risultati invariati.
Le prove comprendono la scadenza a 500 ms durante una risposta radar da 2,5 s e le due testate
con 104 °F su schermo da 360 dp (332 dp nella griglia), testo al 200%, RTL chiaro e LTR scuro.
APK debug compilato; test strumentali compilati ma non eseguiti.
