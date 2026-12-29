#!/usr/bin/env bash
#
# Recupera una copia de deploy/backup.sh.
#
#   ./deploy/restore.sh --probar <copia>   La abre en una base de datos aparte, cuenta lo que hay y la borra. No toca nada
#   ./deploy/restore.sh <copia>            SUSTITUYE los datos actuales por los de la copia. Pregunta antes

set -euo pipefail

only_try=false
if [[ "${1:-}" == "--probar" ]]; then only_try=true; shift; fi
if [[ $# -ne 1 || ! -f "$1" ]]; then
    echo "Uso: $0 [--probar] <copia.dump>" >&2
    exit 1
fi
file="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"
cd "$(dirname "$0")/.."

in_db() { docker compose exec -T db sh -c "$1"; }

new="divishare_copia"
in_db "dropdb -U \"\$POSTGRES_USER\" --if-exists --force $new && createdb -U \"\$POSTGRES_USER\" $new" < /dev/null
# Primero se recupera entera aparte: si la copia está mal, los datos actuales siguen en su sitio
if ! in_db "pg_restore -U \"\$POSTGRES_USER\" -d $new --no-owner --exit-on-error" < "$file"; then
    in_db "dropdb -U \"\$POSTGRES_USER\" --force $new" < /dev/null
    echo "La copia no se puede recuperar. No se ha cambiado nada." >&2
    exit 1
fi
in_db "psql -U \"\$POSTGRES_USER\" -d $new -At -F ': ' -c \"SELECT 'Cuentas de usuario', count(*) FROM users UNION ALL SELECT 'Grupos', count(*) FROM groups UNION ALL SELECT 'Gastos', count(*) FROM expenses UNION ALL SELECT 'Pagos', count(*) FROM settlements\"" < /dev/null

if $only_try; then
    in_db "dropdb -U \"\$POSTGRES_USER\" --force $new" < /dev/null
    echo "La copia está bien. No se ha cambiado nada."
    exit 0
fi

read -r -p "Se van a SUSTITUIR los datos actuales por los de esta copia. Escribe SI para seguir: " answer
if [[ "$answer" != "SI" ]]; then
    in_db "dropdb -U \"\$POSTGRES_USER\" --force $new" < /dev/null
    echo "No se ha cambiado nada."
    exit 1
fi

old="divishare_antes_$(date +%Y%m%d%H%M%S)"
docker compose stop api
in_db "psql -U \"\$POSTGRES_USER\" -d postgres -v ON_ERROR_STOP=1 -c \"ALTER DATABASE \\\"\$POSTGRES_DB\\\" RENAME TO $old\" -c \"ALTER DATABASE $new RENAME TO \\\"\$POSTGRES_DB\\\"\"" < /dev/null
docker compose start api
echo "Recuperada. Los datos de antes siguen en la base de datos $old: bórrala cuando compruebes que todo va bien:"
echo "  docker compose exec db sh -c 'dropdb -U \"\$POSTGRES_USER\" $old'"
