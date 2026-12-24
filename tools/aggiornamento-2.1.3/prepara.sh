#!/usr/bin/env bash
# Mette nella worktree della 2.1.3 la prova che ne riempie l'archivio, o riporta qui quello che ha prodotto.
#   prepara.sh porta <worktree 2.1.3>     copia la prova e i suoi attrezzi nella worktree
#   prepara.sh riporta <worktree 2.1.3>   copia archivi e inventari fra le risorse delle prove di :app
set -euo pipefail
qui="$(cd "$(dirname "$0")/../.." && pwd)"
dove="${2:?serve la worktree della 2.1.3}"
prove="app/src/test/kotlin/dev/pampa/fluidweather/aggiornamento"
risorse="$qui/app/src/test/resources/aggiornamento-2.1.3"
case "${1:-}" in
  porta)
    case "$(git -C "$dove" rev-parse HEAD)" in 656b52b2*) ;; *) echo "non è il tag stable-fluidweather-v2.1.3" >&2; exit 1 ;; esac
    mkdir -p "$dove/$prove"
    cp "$qui/$prove/"{MeteoFinto,TelefonoFinto,Inventario}.kt "$qui/tools/aggiornamento-2.1.3/Archivio213Test.kt" "$dove/$prove/"
    cp "$qui/tools/aggiornamento-2.1.3/prove.gradle" "$dove/app/prove.gradle"
    grep -q "prove.gradle" "$dove/app/build.gradle" || printf "\napply from: 'prove.gradle'\n" >> "$dove/app/build.gradle"
    ;;
  riporta)
    mkdir -p "$risorse"
    cp "$dove/app/build/archivio-2.1.3/"*.zip "$dove/app/build/archivio-2.1.3/"*.json "$risorse/"
    du -cb "$risorse"/* | tail -1
    ;;
  *) sed -n 2,4p "$0" >&2; exit 1 ;;
esac
