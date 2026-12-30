# Avisos, invitaciones y gastos que se repiten

## Avisos

En el navegador no hay que configurar nada: el servidor crea sus claves la primera vez y las guarda en la tabla `server_keys`.

1. Cada cambio escribe en `notices` lo que hay que contar, en la misma transacción. Si el cambio falla, no hay aviso.
2. `NoticeDispatcher` junta lo que pasa en unos segundos y lo envía cifrado a los navegadores apuntados (`push_devices`).
3. A Android lo despierta Firebase, **sin decirle qué ha pasado**: la app lo pregunta después (`GET /notifications?after=…`). Google no ve nombres ni importes.
4. Por si Firebase falla o no está, Android también pregunta cada 15 minutos como mínimo. Nada se avisa dos veces.

### Activar Firebase

1. En [console.firebase.google.com](https://console.firebase.google.com), añade Firebase al proyecto DiviShare de Google Cloud, sin Analytics.
2. Añade la app de Android `com.jrb.divishare` y guarda su `google-services.json` en `androidApp/`, en el proyecto de la app.
3. En **Configuración → Cuentas de servicio**, genera una clave privada. **Es secreta: nunca en Git.** En el `.env` del servidor va entera, en base64 y en una línea:
   ```
   FIREBASE_ACCOUNT=…
   ```
4. En el servidor: `docker compose up -d --no-deps api`. En `GET /notifications/key` saldrá `"hasFirebase":true`.

Si la clave se escapa, bórrala en Google Cloud → **Cuentas de servicio → Claves** y genera otra.

### Qué se avisa

| Qué se avisa | A quién |
|:--|:--|
| Gasto nuevo, o repetido | A todo el grupo menos a quien lo añade, con su parte |
| Pago o deuda perdonada | Solo a la otra persona |
| Alguien se une | Al resto del grupo |
| Recordatorio de deuda | A quien debe, una vez cada 12 horas como mucho |

`NoticeText` escribe cada aviso: el **título** dice qué ha pasado y cuánto, y el **texto**, qué supone para quien lo lee. Varios avisos seguidos se resumen en uno. Un pago por confirmar va siempre aparte y en Android se contesta con dos botones.

Los avisos se borran a los 14 días. Si se cambian las claves, hay que volver a activar los avisos en cada navegador.

## Enlaces de invitación

`/i/CODIGO` es la página que se comparte. Ofrece abrir la app, abrir la web (si está `CORS_ALLOWED_ORIGINS`) y descargarla de Google Play (si está `STORE_URL`). No dice nada del grupo, y el código caduca a las 12 horas.

## Gastos que se repiten

`RecurringExpenseWorker` mira cada media hora si toca añadir alguno (`recurring_expenses`). Si el servidor ha estado parado, añade los que falten. Si alguien del reparto deja el grupo, el gasto deja de repetirse.
