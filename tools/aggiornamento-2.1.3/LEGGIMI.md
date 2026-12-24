# L'archivio della 2.1.3 per la prova dell'aggiornamento

In `app/src/test/resources/aggiornamento-2.1.3/` ci sono i file che la **2.1.3 vera** (tag `stable-fluidweather-v2.1.3`, `656b52b2`) lascia
sul telefono, compressi, e accanto a ognuno quello che lei stessa ne diceva (`*.json`: conteggi, valori, impronte, chiavi). Li legge
`app/src/test/kotlin/dev/pampa/fluidweather/aggiornamento/`. Tutto è inventato: Bologna, Sydney, chiavi che cominciano per `FINTA-`.

| Archivio | Che telefono è |
|---|---|
| `pieno` | Un mese a Bologna: quattro modalità, un viaggio in collina, un riavvio, taratura con quota, due località, tre momenti, tutte le preferenze cambiate, widget, chiavi, una pioggia già annunciata e un'allerta già mostrata. |
| `nuovo` | Appena installata, ferma alla prima pagina dell'introduzione, senza permessi. |
| `senza-quota` | Due giorni di vita, con una posizione che non porta mai la quota: la taratura non sa a che altezza fu fatta. |

L'archivio enorme non sta qui: la prova gonfia `pieno` al volo. `beta-1.json` è la migrazione del database della `2.2.0-beta.1`, parola per parola.

## Come si rifanno

```bash
git worktree add --detach ../agg-2.1.3-archivio stable-fluidweather-v2.1.3
git -C ../agg-2.1.3-archivio submodule update --init engine        # a055257f
echo "sdk.dir=/opt/android-sdk" > ../agg-2.1.3-archivio/local.properties
tools/aggiornamento-2.1.3/prepara.sh porta ../agg-2.1.3-archivio
# nella worktree della 2.1.3, dalla coda gradle-slots:
#   :app:testDebugUnitTest --tests '*Archivio213Test' --max-workers=2
tools/aggiornamento-2.1.3/prepara.sh riporta ../agg-2.1.3-archivio
```

Il codice di produzione della 2.1.3 non cambia: si aggiungono una prova (`Archivio213Test.kt`) e le sue dipendenze (`prove.gradle`). La rete, il
Keystore, il sensore e l'orologio sono finti e stanno in `MeteoFinto.kt` e `TelefonoFinto.kt`, gli stessi file che usa la prova di qui.
Gli archivi insieme restano sotto i 300 KB.

L'aggiornamento avviene sempre il 19 novembre 2026 alle 09:20 UTC. Per un telefono vero serve la data del giorno: `AGG213_T0=<data>T09:20:00Z`
nell'ambiente del comando, e quell'archivio **non si riporta qui** ([la prova sul telefono](../../docs/prove/AGGIORNAMENTO-2.1.3.md)).
