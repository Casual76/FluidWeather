# La 2.2.0 sopra la 2.1.3 su un emulatore · copione del 25 dicembre

Verso le 12:30, 20 minuti, sul PC e senza Alessio. **Il VIA lo dà `[Fluid engine v4]`.** I passi lunghi e il perché stanno in
[AGGIORNAMENTO-2.1.3.md](AGGIORNAMENTO-2.1.3.md); qui c'è solo quello che si fa in questa finestra.

**Emulatore:** x86_64, Android 14 o più recente, 360–420 dp di larghezza, 2 GB di memoria per il telefono finto e circa 4 GB liberi sul PC. Uno
già pronto va bene, senza altre app Pampa dentro; se ce ne sono, uno nuovo. Mai un dispositivo vero: ogni comando porta `-s emulator-XXXX`.

| File | Byte | SHA-256 |
|---|---|---|
| `fluidweather-phone-debug-2.1.3-656b52b2.apk` | 71.766.970 | `149fa16282f75b23127513795b4a3734e0b7b235b1da92e4e385a2419730029c` |
| `pieno-2026-12-25.tar`, l'archivio di un mese di uso, tutto inventato | 1.269.760 | `80cfca47ab6ebf39c01eeeb4d2e4a9628ab05ac99768933aa6212200ef20f209` |
| `pieno-2026-12-25.json`, che cosa aspettarsi | 18.857 | `ffab815a62417205b93ea836c9f3b1581adaabae9cb6300cd26c29278bae6c98` |
| `fluidweather-phone-debug-689fb356.apk`, la 2.2.0 | 97.494.744 | `058320306c0f1e2000349328c4731a42ca51e112f35329b061e4edf345d48ab2` |

Si usa la 2.2.0 di debug e non quella di `staging`: la seconda ha solo codice ARM e su un emulatore x86_64 può non installarsi. L'app compressa si
prova sull'S25.
Con l'aggiornamento il nome sotto l'icona passa da «FluidWeather» a «FluidWeather prova»: è voluto e vale solo per le copie di prova.

**Non più `42e2abfb` né `70bc9e8b`:** le review ci hanno trovato errori negli avvisi di pioggia di chi aggiorna, corretti in `689fb356`. Le tre copie
hanno la stessa dimensione: si distinguono solo dall'impronta. L'archivio ha una pioggia
annunciata in mattinata: se a Bologna è asciutto **non deve uscire** «Pioggia in esaurimento · Dovrebbe aver già smesso». Se esce, è un KO.
«Pioggia più forte in arrivo» invece può essere giusta: scrivere ora, testo e cielo di quel momento, e il giudizio si dà dopo.

## I passi

| Min | Che cosa | Esito atteso |
|---|---|---|
| 0–2 | `getprop ro.kernel.qemu` o il nome `emulator-` provano che è un emulatore. Fuso `Europe/Rome`, ora giusta. Posizione finta: `adb -s … emu geo fix 11.3387 44.4938 54`. `dev.pampa.fluidweather*` assente. | — |
| 2–6 | Il punto 2 di [AGGIORNAMENTO-2.1.3.md](AGGIORNAMENTO-2.1.3.md): 2.1.3 installata, permessi, archivio dentro. Aprirla: località, momenti, Aspetto come nel `.json`. Mettere sulla schermata **un widget e l'icona**. Scatto della schermata e della tendina. | La 2.1.3 si apre senza introduzione. |
| 6–7 | `adb install -r` della 2.2.0. **Non aprirla.** Annotare `versionCode`, `firstInstallTime`, `lastUpdateTime`. | `Success`; `firstInstallTime` non cambia. |
| 7–12 | Cinque minuti senza aprire: scatto della schermata e della tendina, `dumpsys alarm` filtrato su `.debug`. | L'icona e il widget sono dov'erano; il widget si ridisegna da solo. `MaximaAlarmReceiver` e `DailySummaryReceiver` una volta sola. Nessun avviso ripetuto di pioggia o allerta. |
| 12–18 | Aprire **toccando l'icona**, cronometrando il primo avvio. Poi la tabella del punto 4: Home, località, momenti, Aspetto («Indaco» acceso), Notifiche, Servizi e chiavi, Motore, Diagnostica. | Come nella tabella. Le due chiavi finte ci sono: la cassaforte funziona sul Keystore vero. |
| 18–19 | Chiudere dai recenti e riaprire. | Uguale, nessun doppione. |
| 19–20 | `adb uninstall dev.pampa.fluidweather.debug`; `pm list packages -u` non la trova. Emulatore come prima. | — |

Se il tempo finisce si salta la coda della riga 12–18, **mai il ripristino**. Le interruzioni (punto 5) solo se avanza tempo: sono già provate sul
computer. Un KO ha i passi per rifarlo e uno scatto; `logcat -d` solo dell'app, mai `-c`.
