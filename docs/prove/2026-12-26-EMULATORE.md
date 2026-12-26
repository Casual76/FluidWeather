# La 2.2.1 sopra la 2.2.0 su un emulatore · copione del 26 dicembre

Circa 25 minuti, sul PC e senza Alessio, dopo Classeviva. La 2.2.1 tocca le chiavi API, «Cancella tutti i dati», il radar e l'avvio: qui si
guarda solo quello che sul computer non si può provare, cioè il Keystore vero, i file di MapLibre e il primo avvio dopo l'aggiornamento.

**Emulatore:** x86_64, Android 14 o più recente, 360–420 dp di larghezza. Mai un dispositivo vero: ogni comando porta `-s emulator-XXXX`. Prima di
cominciare `pm list packages dev.pampa.fluidweather.debug` deve essere vuoto. I due APK sono di debug, con la stessa firma: `run-as` funziona e
l'app vera non si tocca.

| File | `versionCode` | Byte | SHA-256 |
|---|---|---|---|
| `fluidweather-2.2.0-debug-06221749.apk` | 28 | 90.254.491 | `f18481825cf0f73021f8f4f8c52ec2624c9c074658b08975fd8f8a62a0c190be` |
| `fluidweather-2.2.1-debug-6efd798d.apk` | 29 | 90.307.463 | `066b4823d9c35f7d489dbaf12bdf94e2bc62fbaecab536eebf4d32c505ffc1ae` |

La 2.2.1 di qui è sull'engine 4.0.0; con la 4.0.1 si rifà e cambiano byte e impronta.

**Chiavi:** solo finte, che cominciano per `FINTA-`. Con una chiave finta i livelli temperatura e vento restano vuoti: è giusto così.

```bash
P=dev.pampa.fluidweather.debug
cartella() { adb -s emulator-XXXX shell run-as $P ls -la "$@"; }
```

## I passi

| # | Che cosa | Esito atteso |
|---|---|---|
| 1 | 2.2.0 di debug, permessi, primo avvio fino in fondo. Aggiungere una località inventata. In **Impostazioni, Servizi e chiavi** salvare `FINTA-uno` per OpenWeatherMap e `FINTA-due` per un altro servizio. Aprire il radar, muovere la mappa per un minuto, scegliere il livello temperatura. | `cartella files` mostra `mbgl-offline.db`: annotare i byte. |
| 2 | `adb install -r` della 2.2.1, poi aprire toccando l'icona, cronometrando. | `Success`, `firstInstallTime` uguale. Home in pochi secondi, località al suo posto. **La finestra delle novità non esce.** |
| 3 | Servizi e chiavi. | Le due chiavi risultano «Salvata», scritta intera, con «Rimuovi» accanto. Nessun avviso in cima alla pagina. |
| 4 | Togliere la chiave OpenWeatherMap con «Rimuovi» e confermare. `cartella files`. Poi riaprire il radar. | La chiave non c'è più. `mbgl-offline.db` sparito o molto più piccolo. Il radar si apre e ridisegna la mappa. |
| 5 | Rimettere `FINTA-uno`, aprire il radar, poi **Impostazioni, Dati e privacy, Cancella tutti i dati**. `cartella files` prima e dopo. Riaprire il radar. | Dopo non resta né `mbgl-offline.db` né i suoi `-wal`, `-shm`, `-journal`. L'app non si chiude da sola; il radar riaperto funziona. |
| 6 | Il file delle chiavi rovinato: salvare `FINTA-tre`, chiudere con `am force-stop`, cambiare un byte (comando qui sotto), riaprire Servizi e chiavi. | «Le chiavi salvate si sono rovinate», con la spiegazione sopra il tasto. «Ho capito» lo toglie e alla riapertura non torna. Una chiave nuova si salva. In `no_backup/provider_keys_da_parte` c'è una copia. |
| 7 | Se si può: Pampa Store installato ma muto. Con un'immagine che accetta `adb root`, `kill -STOP` sul processo dello Store, poi aprire FluidWeather da chiusa. Alla fine `kill -CONT`. | La Home si apre entro 5 secondi con i suoi dati. Non resta una pagina vuota. |
| 8 | `logcat -d` solo dell'app, mai `-c`: cercare `FINTA-` e `FATAL`. | Nessuna riga con `FINTA-`. Nessun arresto. |
| 9 | `adb uninstall $P`. | `pm list packages -u` non la trova più. |

Il byte del passo 6, a metà del file:

```bash
F=no_backup/fluid-vault/provider_keys/datastore/keys.preferences_pb.fv
N=$(adb -s emulator-XXXX shell run-as $P stat -c %s $F | tr -d '\r')
adb -s emulator-XXXX shell "run-as $P sh -c 'printf \"\\377\" | dd of=$F bs=1 seek=$((N / 2)) conv=notrunc'"
```

Se per caso quel byte valeva già `377` il file resta buono: rifarlo un byte più avanti.

Se il tempo manca si salta il 7, mai il 9. Un KO ha i passi per rifarlo, uno scatto e le righe del registro dell'app.
