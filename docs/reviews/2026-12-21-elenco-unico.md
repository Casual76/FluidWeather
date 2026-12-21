# Review generale del 21/12/2026 · elenco unico

Due review indipendenti di Claude Opus 5.6 su tutta l'app, commit `20a7c78` (engine R39.1):
[funzionamento](2026-12-21-funzionamento.md) (sigle con lettera, prove in
[prove-rosse.patch](2026-12-21-prove-rosse.patch)) e [grafica](2026-12-21-grafica.md) (sigle `G` + numero; immagini sul PC
in `D:\fluidweather-qa\review-grafica-20a7c78\`). Nessuna correzione ancora fatta.

**Ricontrollati nel codice dall'orchestratore:** tutti i P1 (C1, C10, H4, C6, G1, G2, G3) e C2, R1/G22, A1, C13, B1, H2,
G11, G12, G19, G27, G32. Tutti confermati. C1, C10 e H4 sono già nella 2.1.3 pubblica.
**Doppioni fra le due review:** R1 = G22, H6 = G25.
**Non è un difetto:** il modello v3 in produzione (`AppGraph.kt:331`, dall'8/12) contraddice la decisione D-07 scritta il
7/12. Il mandato della review diceva v2 per errore dell'orchestratore. Aspetta la conferma di Alessio.

## Lotti, in ordine di importanza

### 1 · Pioggia e giornata: i numeri devono essere giusti e uguali ovunque
| Sigla | Gravità | Che cosa |
|---|---|---|
| C10 | P1 | La pioggia oraria è letta un'ora dopo quella in cui cade |
| H4 | P1 | Massima e minima di oggi contano solo le ore che restano |
| G1 | P1 | Nella stessa Home «Pioggia non prevista», «la pioggia è possibile» 46% e «Finestra asciutta» con ore al 45% |
| G3 | P1 | L'icona del giorno nasconde i temporali, e la regola è diversa fra tessera, pagina e widget |
| C9 | P2 | Fonti concordi fuse sfasate di un'ora |
| G13, G20, G28, G29 | P2 | Grafico a 5 minuti da un dato orario; «10°» con massima 9°; icona inventata senza dato; orologio che si contraddice |
| H3, NUM1 | P3 | Prima riga della tessera = ieri; «-0°» |

### 2 · Posizione in background, avvisi e allerte
| Sigla | Gravità | Che cosa |
|---|---|---|
| C1 | P1 | Senza posizione in background: barometro muto, orologio vuoto, avvisi di un'altra città con scritto «dove sei» |
| C6 | P1 | Allerte Meteoalarm abbinate per nome: perse col telefono in inglese e in molti posti esteri |
| G2 | P1 | Allerta arancione disegnata rossa e rossa disegnata rosa, livello mai scritto, posizione bassa |
| C14, L1 | P2 | Widget fermo su una posizione vecchia; permesso chiesto in un modo che alcune versioni di Android 12 ignorano |
| G27 | P2 | L'avviso del barometro dice «tocca» ma non si tocca |
| C5, C12, H5, N1, A6 | P3 | Fusi nelle notifiche, avvisi scaduti in tendina e in Home, segnalazioni senza posizione |

### 3 · Dati, radar e Aria
| Sigla | Gravità | Che cosa |
|---|---|---|
| C2 | P2 | Archivi con coordinate mai ripuliti se il riepilogo è spento (di serie) |
| R1 = G22 | P2 | Radar aperto senza rete fermo su «radar…»; dopo ore mostra fotogrammi vecchi |
| H2, H1, A2 | P2 | Alba, tramonto, «oggi» e orari di Aria sbagliati per i posti lontani |
| A1 | P2 | «Milano Marittima» diventa Milano |
| C13, B1 | P2 | Luogo Pampa perso al primo sync; ritaratura senza rete buttata |
| H6 = G25, G26 | P2 | Ricerca e segnalazione fallite senza messaggio |
| H7, L2, L3, L4, R2, C11, PRIV1, TIME1, A4 | P3 | Vedi rapporto |

### 4 · Leggibilità: telefono stretto, testo grande, cielo chiaro
| Sigla | Gravità | Che cosa |
|---|---|---|
| G4 | P2 | Testata bianca sul cielo chiaro: contrasto 2,4–3,1:1 |
| G7, G8 | P2 | Etichette tagliate a 360 dp già col testo normale (Dettagli, Giornaliero) |
| G9, G10 | P2 | Parole spezzate al 130–200%; assi dei grafici che si toccano |
| G11 | P2 | Widget: col testo grande la temperatura si rimpicciolisce |
| G12 | P2 | Tasto del menu della Home senza nome per TalkBack |
| G16, G21, G23, G24 | P2 | Linea sopra le cifre; radar senza scala su Temperatura e Vento, legenda fuori posto, nomi lunghi |

### 5 · Coerenza e rifinitura
| Sigla | Gravità | Che cosa |
|---|---|---|
| G17 | P2 | Temperatura con colori diversi fra app, widget e radar |
| G32 | P2 | Le icone animate girano a ogni fotogramma dello schermo: causa certa, costo da misurare sul tablet |
| G5, G14, G15 | P2 | Bordo delle nuvole; vetri chiari e scuri nella stessa barra; pillola sopra i chip |
| G6, G18, G19, G30, G31, G33 | P2 | Nomi e scale incoerenti |
| P3 della grafica | P3 | Vedi rapporto |

## Dal giro sul Tab S9 del 21/12
Tasto del menu senza nome = G12. «pioggi» tagliato = P3 della grafica. «Bologna» vicino alla barra di sistema = «Da vedere sul
dispositivo», punto 3. In più, non trovata dalle review: la tessera Precipitazioni legge a TalkBack l'orario grezzo
(`17:00 +01:00 [Europe/Rome]`) e «MODELLO» in maiuscolo → lotto 4.

## Da decidere
- Permesso «Consenti sempre» per la posizione (C1).
- Modello v3 confermato, e D-07 aggiornata.
- Sospetti S1–S14 e la parte «Da vedere sul dispositivo» della grafica: nella prossima finestra sui dispositivi.
