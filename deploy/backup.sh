#!/usr/bin/env bash
#
# Copia de seguridad de la base de datos. Se lanza sola cada noche con cron (deploy/programar.sh).
#
#   ./deploy/backup.sh
#
# La deja en ~/copias/divishare (cámbialo con BACKUP_DIR), borra las de más de 14 días (BACKUP_DAYS) y, si el .env tiene
# BACKUP_UPLOAD_URL, sube otra fuera del servidor.

set -euo pipefail
cd "$(dirname "$0")/.."
# Lleva datos personales: solo la lee quien la hace
umask 077

DIR="${BACKUP_DIR:-$HOME/copias/divishare}"
DAYS="${BACKUP_DAYS:-14}"
UPLOAD="$(sed -n 's/^BACKUP_UPLOAD_URL=//p' .env 2>/dev/null | tail -1 | tr -d "\"'\r")"

mkdir -p "$DIR"
file="$DIR/divishare-$(date +%Y-%m-%d-%H%M%S).dump"
log="$(mktemp)"
finish() {
    local status=$?
    trap - EXIT
    rm -f "$file.part"
    if [[ $status -ne 0 ]]; then
        echo "$(date '+%F %T') ERROR: la copia no se ha hecho bien" >&2
        cat "$log" >&2
    fi
    rm -f "$log"
    exit "$status"
}
trap finish EXIT

docker compose exec -T db sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc' > "$file.part" 2> "$log"
# Una copia que no se puede leer no es una copia
docker compose exec -T db pg_restore --list < "$file.part" > /dev/null 2> "$log"
mv "$file.part" "$file"
echo "$(date '+%F %T') Copia hecha: $file ($(du -h "$file" | cut -f1))"

if [[ -n "$UPLOAD" ]]; then
    # La dirección va por la entrada estándar: en la línea de órdenes la vería cualquiera que mire los procesos
    printf 'url = "%s/%s"\n' "${UPLOAD%/}" "$(basename "$file")" | curl -fsS --retry 3 --max-time 600 -T "$file" -K - -o /dev/null 2> "$log"
    echo "$(date '+%F %T') Copia subida fuera del servidor"
else
    echo "$(date '+%F %T') AVISO: solo está en este servidor. Falta BACKUP_UPLOAD_URL en el .env"
fi

# Al final, y solo si lo de arriba ha ido bien: así nunca se borran las antiguas sin tener una nueva
find "$DIR" -name 'divishare-*.dump' -mtime "+$DAYS" -delete
