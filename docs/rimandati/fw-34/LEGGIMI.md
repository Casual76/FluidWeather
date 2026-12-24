# FW-34 · Un pezzo di vetro che se ne va da solo lascia la capsula vuota

Engine R39.2 (`v4.0.0-r39.2`), `FluidGlassContainer` con un `FluidGlassButton` che esce dalla composizione senza un vicino in cui rientrare.

- [`prima-r39.2.png`](prima-r39.2.png): Home a 360 dp, 10 dp di scorrimento verso l'alto a fotogramma (16 ms), un riquadro per fotogramma. La scritta
  sparisce fra il 24 e il 29; la capsula vuota resta fino al 48 e nel 49–50 taglia ancora il numero della testata.
- [`dopo-ripiego.png`](dopo-ripiego.png): lo stesso momento col ripiego dell'app, 170 ms, vetro e scritta insieme.
- [`SondaPillolaTest.kt.txt`](SondaPillolaTest.kt.txt): la sonda del primo filmato. Va rinominata `.kt` e messa in
  `feature-home/src/test/kotlin/dev/pampa/fluidweather/feature/home/`; `FLUIDWEATHER_SHOTS=<cartella>` salva i fotogrammi.
- `CompactPillLeavesTest` è la prova che resta nell'app: deve passare anche con l'engine nuovo e senza ripiego.

**Con la R40:** togliere da `CompactHeader` tutto ciò che sta sotto il commento «FW-34» e rilanciare `CompactPillLeavesTest` e `HomeHeaderUiTest`.
