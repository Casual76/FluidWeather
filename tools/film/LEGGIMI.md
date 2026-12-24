# Le immagini per il film di lancio

Schermate ferme, 1440 × 3120, tema chiaro, italiano, dati inventati, senza barra di stato. Vengono dal codice dell'app: nessun telefono.
La prova sta fuori dalla suite, si copia solo per scattare.

1. Copiare `FilmDiLancio.kt` in `app/src/test/kotlin/dev/pampa/fluidweather/`.
2. Dalla coda `gradle-slots`, con `FLUIDWEATHER_SHOTS=<cartella>`: `:app:testDebugUnitTest --tests '*FilmDiLancio'`. Gli scatti vanno in `<cartella>/film`.
3. `python3 tools/film/componi.py <cartella>/film <uscita>` compone `weather-fondo.png`.
4. Togliere la copia da `app/src/test`.

I bordi dei comandi in `weather-comandi.json` si ricavano da `home-comandi.json` (area che si tocca) e, dove il vetro è più piccolo, dai pixel.
Raggi: tessere 22 dp, foglio 38 dp, tasti e capsule metà altezza; un dp sono 4 pixel.
