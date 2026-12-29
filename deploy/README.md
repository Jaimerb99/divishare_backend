# Copias de seguridad

| Orden, en la carpeta del servidor | Qué hace |
|:--|:--|
| `./deploy/programar.sh` | Programa la copia de cada noche, hace una ahora y comprueba que se puede recuperar |
| `./deploy/backup.sh` | Hace una copia en `~/copias/divishare`. Guarda las de 14 días |
| `./deploy/restore.sh --probar <copia>` | Comprueba una copia sin tocar nada |
| `./deploy/restore.sh <copia>` | **Sustituye** los datos actuales por los de la copia. Pregunta antes y conserva los de antes |

Las copias se quedan en el mismo servidor. Para tener otra fuera, pon `BACKUP_UPLOAD_URL` en el `.env`.
