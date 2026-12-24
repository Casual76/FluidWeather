# La 2.2.0 sopra la 2.1.3 pubblicata

Chi ha la 2.1.3 da mesi ha sul telefono letture, taratura, località, momenti e preferenze. Questa pagina dice che cosa è già provato sul
computer, che cosa solo un dispositivo può dire, e come rifarlo **senza toccare l'app di Alessio**.

## Che cosa è già provato

L'archivio l'ha riempito la **2.1.3 vera** (tag `stable-fluidweather-v2.1.3`, `656b52b2`), che accanto ha scritto quello che ne diceva:
[come si rifà](../../tools/aggiornamento-2.1.3/LEGGIMI.md). Le prove stanno in `app/src/test/kotlin/dev/pampa/fluidweather/aggiornamento/`:
i file si mettono al loro posto prima che nasca l'app, poi parte `FluidWeatherApp`, arriva `MY_PACKAGE_REPLACED` e si confronta tutto.

**Non si perde niente di quello che l'utente ha fatto o scelto.** Le dieci tabelle sono uguali riga per riga, al primo e al secondo avvio. Le
chiavi delle preferenze nell'archivio pieno sono 164:

| Sorte | Quante | Quali |
|---|---|---|
| Tenute, stesso file e stesso valore | 73 | Tutte le preferenze, taratura, memoria del barometro, registro degli avvisi, climatologia, widget. |
| Spostate | 2 | `provider_keys/*`: dal file in chiaro alla cassaforte cifrata. Il file in chiaro si cancella. |
| Riscritte per mestiere | 1 | `learning/platt_version`: la versione delle regole di oggi. |
| Lasciate apposta | 15 | `ai/*` e `ai_keys/*`: l'assistente con le chiavi proprie non c'è più (D-01). Via anche la chiave del Keystore e `cache/ai`. |
| Lasciate apposta | 73 | `learning/platt_*`: la ricalibrazione personale imparata con le regole di prima (`board-2`). Riparte da zero. |
| **Perse** | **0** | |

Restano nel database, ma l'app non li conta più: i pronostici, gli esiti e la classifica della pioggia segnati `board-2` (il motore era un altro)
e le verifiche sui millimetri, che confrontavano ore diverse. Ricominciano la ricalibrazione, che vuole 100 verifiche per finestra, e la parte sulla
pioggia nella classifica dei servizi. Temperatura, vento, pressione e nuvole restano: nell'archivio pieno 1.392 verifiche su 1.740.

**La pulizia toglie letture vecchie, ed è voluta.** Tutte e due le versioni tengono 30 giorni di barometro, 60 di verdetti, 180 di verifiche, due
anni di apprendimento. La 2.1.3 però puliva solo nel giro del riepilogo giornaliero, che di serie è spento: chi non l'ha acceso ha mesi di
letture, e la 2.2 toglie quelle oltre i 30 giorni al primo giro dopo che un servizio ha confermato l'ora. Con 120 giorni in archivio se ne vanno
i tre quarti. Chi vuole tenerle le esporta **prima** di aggiornare: Impostazioni, Dati e privacy.

**Due cose cambiavano, e sono corrette.** Chi aggiornava mentre pioveva risentiva la pioggia già annunciata dalla 2.1.3 (`0d4b4d4e`); chi aveva
scelto «Indaco» non lo ritrovava fra i colori (`dd0007d3`).

**Una resta, e passa da sola.** Chi ha una taratura fatta senza quota, quando la quota arriva vede fino a un'ora una pressione al livello del mare
più alta di circa 6 hPa (a Bologna, 54 m), detta sicura. Poi si corregge in un passo solo; con la 2.1.3 ci volevano giorni.

## Che cosa solo un dispositivo può dire

1. L'icona sulla schermata. Apre `.MainActivity` come nella 2.1.3 (D-33), quindi deve restare dov'era messa a mano.
2. La tendina. Gli avvisi della 2.1.3 ancora aperti: se Android li toglie, o se restano accanto a quelli nuovi.
3. Il widget già messo: si ridisegna da solo o resta quello di prima finché non lo si tocca.
4. Le sveglie della modalità Massima e del riepilogo dopo la sostituzione dell'APK, senza riaprire l'app.
5. La cassaforte sul Keystore vero, e quanto dura il primo avvio con un archivio grande su un telefono lento.
6. La firma vera: l'aggiornamento dall'APK pubblico, che ha un altro certificato.

## La coppia di APK di prova

Tutti `dev.pampa.fluidweather.debug`, firmati con la stessa chiave di debug (SHA-256 `f95bf6c3858e4730f4fe9d46a0958a4c3083d568ab67bc5c649d5336277ed1fe`).
Convivono con l'app vera, `dev.pampa.fluidweather`, che **non si tocca**: mai un comando senza `.debug` in fondo al nome. Stanno sulla VM in
`/home/builder/fluidweather-agg213/`.

| APK | `versionCode` | Byte | SHA-256 |
|---|---|---|---|
| `fluidweather-phone-debug-2.1.3-656b52b2.apk` | 24 | 71.766.970 | `149fa16282f75b23127513795b4a3734e0b7b235b1da92e4e385a2419730029c` |
| `fluidweather-phone-debug-2.2.0-1f4bdd06.apk` | 26 | 90.729.110 | `0508927708c21a8a38aec03d1c0d4cc2a67c7ed443aa4236a6676c44c8d6a1cd` |
| `fluidweather-phone-staging-2.2.0-1f4bdd06.apk` | 26 | 29.152.320 | `a995cada5c404f16165d72354033dbd42e102c5012e3a99ab9919fb1bbd14676` |

Certificato e `versionCode` letti con `apksigner` e `aapt2`: uguale il primo in tutti e tre, crescente il secondo. Accanto ci sono
`pieno-2026-12-24.tar` e il suo inventario, buoni solo per il 24 dicembre. Se il codice cambia, i due APK nuovi si rifanno.

## Su un emulatore o su un telefono

Un telefono di Alessio vuole il suo VIA e le regole di [2026-12-24-DISPOSITIVI.md](2026-12-24-DISPOSITIVI.md); prima di cominciare
`pm list packages dev.pampa.fluidweather.debug` deve essere vuoto, o si perde un'altra prova in corso.

**1. L'archivio con la data di oggi.** Quello delle prove è del 19 novembre: su un telefono vero sarebbe più vecchio di 30 giorni e verrebbe
pulito. Nella worktree della 2.1.3 si rifà con la data del giorno, alle 09:20 UTC, e dalla coda `gradle-slots`:

```bash
export AGG213_T0=$(date -u -d '9 hours ago 20 minutes ago' +%Y-%m-%dT09:20:00Z)   # oggi, o ieri se non sono ancora le 09:20 UTC
#   poi il comando della coda, dallo stesso terminale: :app:testDebugUnitTest --tests '*Archivio213Test' --rerun --max-workers=2
cd app/build/archivio-2.1.3 && mkdir -p pieno && unzip -qo pieno.zip -d pieno && tar -C pieno -cf pieno.tar .
```

`pieno.json` accanto dice che cosa aspettarsi. In un terminale con `AGG213_T0` non si lanciano le prove della 2.2: valgono solo per il 19
novembre. Meglio usarlo in giornata: pioggia e allerta già annunciate sono di quella mattina.

**2. La 2.1.3 con l'archivio dentro.** `run-as` funziona perché questo APK è di debug. L'app si apre una volta e si chiude, così le cartelle ci sono.

```bash
P=dev.pampa.fluidweather.debug
adb install fluidweather-phone-debug-2.1.3-656b52b2.apk
adb shell pm grant $P android.permission.ACCESS_FINE_LOCATION
adb shell pm grant $P android.permission.ACCESS_COARSE_LOCATION
adb shell pm grant $P android.permission.POST_NOTIFICATIONS
adb shell monkey -p $P -c android.intent.category.LAUNCHER 1 && sleep 10 && adb shell am force-stop $P
adb shell run-as $P rm -f databases/fluidweather.db databases/fluidweather.db-wal databases/fluidweather.db-shm
adb exec-in run-as $P tar -xf - < pieno.tar
adb shell run-as $P ls -l databases files/datastore files/snapshots
```

Senza «Consenti sempre»: è il caso di quasi tutti (D-18). Poi si apre la 2.1.3, si mette un widget e l'icona sulla schermata, si guarda che
Home, località e Impostazioni siano quelle di `pieno.json`, e si annotano gli avvisi in tendina.

**3. L'aggiornamento.** Senza disinstallare e senza riaprire l'app per cinque minuti:

```bash
adb install -r fluidweather-phone-staging-2.2.0-1f4bdd06.apk
adb shell dumpsys package $P | grep -E 'versionCode|firstInstallTime|lastUpdateTime'
adb shell dumpsys alarm | grep -A2 $P
```

`firstInstallTime` resta quello di prima. Lo staging è l'APK che somiglia di più a quello vero (R8, non di debug), ma non accetta `run-as`: per
guardare i file dopo l'aggiornamento si usa l'APK di debug nuovo al suo posto.

**4. Che cosa guardare**, in quest'ordine:

| Dove | Atteso |
|---|---|
| Schermata, prima di aprire | Icona e widget al loro posto; il widget mostra ancora i gradi in °F. Nessun avviso nuovo per la pioggia o l'allerta di stamattina. |
| Sveglie | Ci sono `MaximaAlarmReceiver` e `DailySummaryReceiver`, una volta sola. |
| Home | Niente introduzione. Giornaliero, Pressione, Qualità aria, Barometro, Luna… nell'ordine di `pieno.json`; °F, mmHg, nodi, pollici. Il barometro dà subito il verdetto. |
| Home, una volta | «Avvisi anche ad app chiusa» con «Consenti sempre» e «No, grazie». Alla riapertura non c'è più. |
| Località e momenti | Sydney, Bologna; Pedalata, Turno di notte, Bucato. |
| Aspetto | Una palette, «Indaco» acceso; Scuro, Nero puro; vetro Ridotto; vibrazione spenta. |
| Notifiche | Barometro spento; pioggia, allerte e riepilogo accesi, ore 06:45. |
| Servizi e chiavi | Due chiavi salvate; «Solo ECMWF IFS». |
| Motore e accuratezza | Massima, monitoraggio continuo, quota 54 m, errore del sensore come prima. |
| Diagnostica | «Campioni in archivio» non meno di `barometro/quanti`; l'arresto finto fra gli errori. |
| Secondo avvio, e dopo un'ora | Uguale. Nessun doppione, nessun avviso ripetuto. |

**5. Le interruzioni.** Si riparte dal punto 2, si aggiorna e, appena si apre l'app, `adb shell am force-stop $P`; poi si riapre. Con lo spazio
finito (`adb shell fallocate -l <byte liberi> /data/local/tmp/pieno`, e poi si cancella) l'app può non aprirsi, ma tolto il file deve ritrovare tutto.

**6. Si toglie tutto:** `adb uninstall $P`, e `pm list packages -u` non deve più trovarla.

## L'ultimo passo, con la firma vera

Solo su un **emulatore** e solo da chi ha la chiave: qui l'identificativo è quello dell'app vera, `dev.pampa.fluidweather`.

1. Scaricare `fluidweather-2.1.3.apk` dalla release `stable-fluidweather-v2.1.3` di GitHub (25.033.536 byte) e leggerne il certificato con
   `apksigner verify --print-certs`.
2. Firmare la 2.2.0 con la chiave di sempre: il certificato deve essere lo stesso, il `versionCode` maggiore di 24 (e di 25, la beta).
3. Installare la 2.1.3, usarla qualche minuto (località, un momento, unità, una chiave finta), poi `adb install -r` della 2.2.0.
4. Deve rispondere `Success`: `INSTALL_FAILED_UPDATE_INCOMPATIBLE` vuol dire un'altra firma, e allora **non si pubblica**. Poi la tabella del punto 4.
5. Rifarlo dal Pampa Store, che è la strada vera: la 2.1.3 vede l'aggiornamento e lo installa da sé.

`run-as` qui non funziona: l'archivio finto non si può caricare, si guarda quello che si è fatto a mano.
