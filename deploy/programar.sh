#!/usr/bin/env bash
#
# Deja programada la copia de cada noche. Se puede repetir las veces que haga falta.
#
#   ./deploy/programar.sh
#
# Programa deploy/backup.sh a las 4:45 (hora del servidor), hace ya una copia y comprueba que se puede recuperar.

set -euo pipefail
cd "$(dirname "$0")/.."

[[ -f .env ]] || { echo "Aquí no hay .env: lánzalo en la carpeta del servidor." >&2; exit 1; }
command -v crontab > /dev/null || { echo "Falta cron. En Ubuntu: sudo apt install -y cron" >&2; exit 1; }

echo "1/2 Copia de cada noche"
job="$(printf '%q' "$PWD/deploy/backup.sh")"
# Solo cambia su propia línea: las de otras apps se quedan como están
{ crontab -l 2> /dev/null | grep -vF "$job" || true; echo "45 4 * * * $job >> \$HOME/copias-divishare.log 2>&1"; } | crontab -

echo "2/2 Una copia ahora, y ver que se puede recuperar"
./deploy/backup.sh
last="$(ls -t "${BACKUP_DIR:-$HOME/copias/divishare}"/divishare-*.dump | head -1)"
./deploy/restore.sh --probar "$last"
