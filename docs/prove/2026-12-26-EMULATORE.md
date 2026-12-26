# La 2.2.1 sopra la 2.2.0 su un emulatore · copione del 26 dicembre

Circa 25 minuti, sul PC e senza Alessio, dopo Classeviva. La 2.2.1 tocca le chiavi API, «Cancella tutti i dati», il radar e l'avvio: qui si
guarda solo quello che sul computer non si può provare, cioè il Keystore vero, i file di MapLibre e l'aggiornamento con la firma vera.

**Emulatore:** Android 14 o più recente, 360–420 dp di larghezza. Mai un dispositivo vero: ogni comando porta `-s emulator-XXXX`. Prima di
cominciare `pm list packages dev.pampa.fluidweather` deve essere vuoto.

**Chiavi:** solo finte, che cominciano per `FINTA-`. Con una chiave finta i livelli temperatura e vento restano vuoti: è giusto così.

## Giro A · con la firma vera (10 minuti)

`dev.pampa.fluidweather`: la 2.2.0 pubblicata (codice 28, SHA-256 `397bbe15de10e9aaa2104eb2f9e565b2fbf0d545791b13680eb38728782ef108`), poi la
2.2.1 firmata (codice 29). Qui `run-as` non funziona: si guarda dallo schermo.

| # | Che cosa | Esito atteso |
|---|---|---|
| A1 | 2.2.0, permessi, primo avvio fino in fondo. Aggiungere una località inventata. In **Impostazioni, Servizi e chiavi** salvare `FINTA-uno` per OpenWeatherMap e `FINTA-due` per un altro servizio. Aprire il radar, muovere la mappa per un minuto, scegliere il livello temperatura. | — |
| A2 | `adb install -r` della 2.2.1, poi aprire toccando l'icona, cronometrando. | `Success`, `firstInstallTime` uguale. Home in pochi secondi, località al suo posto. **La finestra delle novità non esce.** |
| A3 | Servizi e chiavi. | Le due chiavi risultano «Salvata», scritta intera, con «Rimuovi» accanto. Nessun avviso in cima alla pagina. |
| A4 | Togliere la chiave OpenWeatherMap con «Rimuovi» e confermare. Riaprire il radar. | La chiave non c'è più. Il radar si apre e ridisegna la mappa. |
| A5 | **Impostazioni, Dati e privacy, Cancella tutti i dati.** Riaprire il radar, poi Servizi e chiavi. | L'app non si chiude da sola. Il radar funziona. La chiave `FINTA-due` c'è ancora: questo tasto lascia le impostazioni, chiavi comprese, ed è voluto. |
| A6 | `logcat -d` solo dell'app, mai `-c`: cercare `FINTA-` e `FATAL`. | Nessuna riga con `FINTA-`. Nessun arresto. |
| A7 | `adb uninstall dev.pampa.fluidweather`. | `pm list packages -u` non la trova più. |

## Giro B · con la copia di debug, per guardare i file (15 minuti)

`dev.pampa.fluidweather.debug`, 2.2.1 da nuova: con lei `run-as` funziona.

```bash
P=dev.pampa.fluidweather.debug
cartella() { adb -s emulator-XXXX shell run-as $P ls -la "$@"; }
```

| # | Che cosa | Esito atteso |
|---|---|---|
| B1 | Primo avvio, `FINTA-uno` per OpenWeatherMap, radar per un minuto col livello temperatura. `cartella files`. | C'è `mbgl-offline.db`: annotare i byte. |
| B2 | «Rimuovi» accanto alla chiave. `cartella files`, poi riaprire il radar. | `mbgl-offline.db` sparito o molto più piccolo. Il radar ridisegna la mappa. |
| B3 | Rimettere `FINTA-uno`, radar, poi «Cancella tutti i dati». `cartella files` prima e dopo. | Dopo non resta né `mbgl-offline.db` né i suoi `-wal`, `-shm`, `-journal`. |
| B4 | Il file delle chiavi rovinato: salvare `FINTA-tre`, `am force-stop`, cambiare un byte (comando qui sotto), riaprire Servizi e chiavi. | «Le chiavi salvate si sono rovinate», con la spiegazione sopra il tasto. «Ho capito» lo toglie e alla riapertura non torna. Una chiave nuova si salva. In `no_backup/provider_keys_da_parte` c'è una copia. |
| B5 | Se si può: Pampa Store installato ma muto. Con un'immagine che accetta `adb root`, `kill -STOP` sul processo dello Store, poi aprire FluidWeather da chiusa. Alla fine `kill -CONT`. | La Home si apre entro 5 secondi con i suoi dati. Non resta una pagina vuota. |
| B6 | `adb uninstall $P`. | `pm list packages -u` non la trova più. |

Il byte del passo B4, a metà del file:

```bash
F=no_backup/fluid-vault/default/provider_keys/datastore/keys.preferences_pb.fv
N=$(adb -s emulator-XXXX shell run-as $P stat -c %s $F | tr -d '\r')
adb -s emulator-XXXX shell "run-as $P sh -c 'printf \"\\377\" | dd of=$F bs=1 seek=$((N / 2)) conv=notrunc'"
```

Se per caso quel byte valeva già `377` il file resta buono: rifarlo un byte più avanti.

Se il tempo manca si salta il B5, mai i due `uninstall`. Un KO ha i passi per rifarlo, uno scatto e le righe del registro dell'app.
