# Prove sul dispositivo dopo l'adozione della R38 (W3)

**Origine:** review indipendente di W3 (Claude Opus 5.5, 15/12/2026, verdetto GO). Il codice non può garantire questi
punti: vanno visti su S25 e Tab S9 nella prossima finestra prenotata dal thread `[Fluid engine v4]`, con APK
compilati sulla VM.

1. **Apertura del radar** su un posto salvato e sul GPS, S25 in verticale e Tab S9 in orizzontale: il pin al centro
   della fascia fra i tasti e la barra del tempo, nessun volo visibile dall'Italia.
2. **Rotazione, ritorno da background e da Recenti:** camera di nuovo sul posto, nord in alto, due dita che non ruotano.
3. **Richieste vere a `tilecache.rainviewer.com`** su apertura, un minuto di riproduzione e lo scrub: sotto 50/min di
   ritmo e 80 di tetto, zero HTTP 429. Caso peggiore: Tab S9 in orizzontale.
4. **Vetro del radar:** si aggiorna quando arrivano tessere a camera ferma (rete lenta). `gfxinfo` durante la
   riproduzione con dissolvenza: `notifyChanged` ora scatta a ogni fotogramma di MapLibre.
5. **Movimento ridotto** (di sistema e dell'app): al cambio di posto la camera salta, non vola.
6. **TalkBack:** «tocca due volte e tieni premuto» apre la sonda sul posto scelto; pressione lunga col dito dopo un
   trascinamento; in modalità aereo il ripiego «Riprova».
7. **PampAI 1.4.0 (engine 3.x) sul Tab S9:** «che tempo fa qui» (GPS) e «a Firenze» (salvato) mostrano le schede; il
   tocco apre la pagina giusta (per il GPS sulla selezione corrente).
8. **Widget e tile:** col widget posato prima dell'aggiornamento (link `-1`) e dopo (`gps`); eseguire anche
   `WeatherWidgetNavigationTest` sul dispositivo.
9. **Impostazioni:** esportazione in Dati e privacy e taratura in Precisione del motore: spostamento dal tasto premuto
   (ora senza scala, FY-60), «Chiudi» con TalkBack (FY-62), testo al 200%.
10. **Aria dalla Home sul GPS:** l'indirizzo della pagina con `-1` accettato da PampAI 1.4.0, e «Continua in PampAI».

**Allerte (W0):** con il canale delle allerte acceso, verificare che la Home mostri il banner quando Meteoalarm ha
un'allerta per la regione e che PampAI risponda con l'elenco (o con «nessuna allerta», mai con un errore).
