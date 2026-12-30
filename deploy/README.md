# Copias de seguridad

| Orden, en la carpeta del servidor | Qué hace |
|:--|:--|
| `./deploy/programar.sh` | Programa la copia de cada noche, hace una ahora y comprueba que se puede recuperar |
| `./deploy/backup.sh` | Hace una copia en `~/copias/divishare`. Guarda las de 14 días |
| `./deploy/restore.sh --probar <copia>` | Comprueba una copia sin tocar nada |
| `./deploy/restore.sh <copia>` | **Sustituye** los datos actuales por los de la copia. Pregunta antes y conserva los de antes |

## Copias en el Mac

Las de arriba se quedan en el servidor: si se pierde, se pierden con él. **En el Mac**, una sola vez:

```bash
./deploy/copias-mac.sh
```

Trae a `~/copias-divishare` las que falten, al iniciar sesión y cada 6 horas, y comprueba que llegan enteras. Guarda las de 90 días y avisa en la pantalla si lleva 3 días sin ninguna nueva.

- **Traerlas ahora:** `./deploy/copias-mac.sh --traer`
- **Dejar de traerlas:** `./deploy/copias-mac.sh --quitar`
- **Ver si van bien:** `tail ~/Library/Logs/divishare-copias.log`

Para recuperar una, súbela al servidor y ábrela con `restore.sh`:

```bash
scp ~/copias-divishare/<copia>.dump divishare:
ssh -t divishare 'cd ~/divishare-backend && ./deploy/restore.sh ~/<copia>.dump'
```

Llevan datos personales: no compartas esa carpeta. El `.env` del servidor no va en ellas: guárdalo en un gestor de contraseñas.

También se pueden subir a otro sitio poniendo `BACKUP_UPLOAD_URL` en el `.env` del servidor.
