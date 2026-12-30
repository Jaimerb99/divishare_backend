#!/usr/bin/env bash
#
# Se lanza en tu Mac, no en el servidor. Trae las copias de la base de datos cada pocas horas, sin que haya que acordarse.
#
#   ./deploy/copias-mac.sh            Lo deja programado y trae ya las que falten
#   ./deploy/copias-mac.sh --traer    Las trae ahora
#   ./deploy/copias-mac.sh --quitar   Deja de traerlas. No borra ninguna
#
# Van a ~/copias-divishare. Llevan datos personales: no dejes esa carpeta compartida ni en la nube sin cifrar.
# No hace copias: trae las que el servidor hace cada noche (deploy/programar.sh). Si el Mac ha estado apagado, trae las de esos días.

set -euo pipefail
umask 077

SERVER="${DIVISHARE_SERVER:-divishare}"
DIR="${DIVISHARE_COPIAS:-${HOME:?}/copias-divishare}"
KEEP_DAYS=90
LATE_DAYS=3
EVERY_SECONDS=21600
LABEL="com.jrb.divishare.copias"
AGENT="${HOME:?}/Library/LaunchAgents/$LABEL.plist"
# macOS no deja que un programa automático lea Documentos ni un disco externo: por eso trabaja con una copia de este archivo
INSTALLED="${HOME:?}/Library/Application Support/DiviShare/copias-mac.sh"
LOG="${HOME:?}/Library/Logs/divishare-copias.log"

say() { echo "$(date '+%F %T') $*"; }
sum_of() { shasum -a 256 "$1" | cut -d' ' -f1; }
remote() { ssh -o BatchMode=yes -o ConnectTimeout=15 "$SERVER" "$@"; }
recent() { find "$DIR" -name 'divishare-*.dump' -mtime "-$LATE_DAYS" | head -1; }

# Un aviso en la pantalla: nadie mira un registro que no sabe que existe
warn_if_late() {
    [[ -z "$(recent)" ]] || return 0
    say "AVISO: no hay ninguna copia de los últimos $LATE_DAYS días"
    osascript -e "display notification \"No hay ninguna de los últimos $LATE_DAYS días. Mira el registro: $LOG\" with title \"Copias de DiviShare\"" > /dev/null 2>&1 || true
}

bring() {
    mkdir -p "$DIR"
    local list hash name part new=0 bad=0
    if ! list="$(remote 'cd ~/copias/divishare && sha256sum divishare-*.dump')"; then
        say "No se puede entrar en el servidor, o no tiene copias"
        warn_if_late
        return 1
    fi
    # Siempre el mismo nombre: una que se quedó a medias la pisa la siguiente
    part="$DIR/a-medias.part"
    while read -r hash name <&3; do
        [[ "$name" =~ ^divishare-[0-9-]+\.dump$ ]] || continue
        [[ ! -e "$DIR/$name" ]] || continue
        # Con su fecha (-p), que es la que dice si son recientes
        if scp -q -p -o BatchMode=yes -o ConnectTimeout=15 "$SERVER:copias/divishare/$name" "$part" && [[ "$(sum_of "$part")" == "$hash" ]]; then
            mv "$part" "$DIR/$name"
            new=$((new + 1))
        else
            say "ERROR: $name no ha llegado entera. Se intentará otra vez"
            bad=1
        fi
    done 3<<< "$list"
    # Solo se borran las viejas si hay una reciente
    [[ -z "$(recent)" ]] || find "$DIR" -name 'divishare-*.dump' -mtime "+$KEEP_DAYS" -delete
    say "Copias nuevas: $new. En total: $(find "$DIR" -name 'divishare-*.dump' | wc -l | tr -d ' '), en $DIR"
    warn_if_late
    return "$bad"
}

install_agent() {
    [[ "$(uname)" == "Darwin" ]] || { echo "Esto es para el Mac, no para el servidor." >&2; exit 1; }
    remote true || { echo "No se puede entrar en el servidor con: ssh $SERVER" >&2; exit 1; }
    mkdir -p "$(dirname "$INSTALLED")" "$(dirname "$AGENT")" "$(dirname "$LOG")"
    cp "$0" "$INSTALLED"
    cat > "$AGENT" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>Label</key><string>$LABEL</string>
    <key>ProgramArguments</key>
    <array><string>/bin/bash</string><string>$INSTALLED</string><string>--traer</string></array>
    <key>RunAtLoad</key><true/>
    <key>StartInterval</key><integer>$EVERY_SECONDS</integer>
    <key>StandardOutPath</key><string>$LOG</string>
    <key>StandardErrorPath</key><string>$LOG</string>
</dict>
</plist>
PLIST
    bring
    launchctl bootout "gui/$(id -u)/$LABEL" 2> /dev/null || true
    # macOS tarda un momento en soltar el anterior
    launchctl bootstrap "gui/$(id -u)" "$AGENT" 2> /dev/null || { sleep 2; launchctl bootstrap "gui/$(id -u)" "$AGENT"; }
    echo "Programado: al iniciar sesión y cada $((EVERY_SECONDS / 3600)) horas. Registro: $LOG"
}

case "${1:-}" in
    "") install_agent ;;
    --traer) bring ;;
    --quitar)
        launchctl bootout "gui/$(id -u)/$LABEL" 2> /dev/null || true
        rm -f "${AGENT:?}"
        echo "Ya no se traen solas. Las que hay siguen en $DIR"
        ;;
    *) echo "Uso: $0 [--traer | --quitar]" >&2; exit 1 ;;
esac
