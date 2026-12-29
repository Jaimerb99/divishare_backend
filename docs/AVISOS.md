# Avisos, invitaciones y gastos que se repiten

## Avisos

No hay que configurar nada: el servidor crea sus claves la primera vez y las guarda en la tabla `server_keys`.

1. Cada cambio escribe en `notices` lo que hay que contar, en la misma transacción. Si el cambio falla, no hay aviso.
2. `NoticeDispatcher` junta lo que pasa en unos segundos y lo envía cifrado a los navegadores apuntados (`push_devices`).
3. Android no usa Firebase: pregunta por lo nuevo (`GET /notifications?after=…`) cada 15 minutos como mínimo. Android decide el momento exacto.

| Qué se avisa | A quién |
|:--|:--|
| Gasto nuevo, o repetido | A todo el grupo menos a quien lo añade, con su parte |
| Pago o deuda perdonada | Solo a la otra persona |
| Alguien se une | Al resto del grupo |
| Recordatorio de deuda | A quien debe, una vez cada 12 horas como mucho |

Los avisos se borran a los 14 días. Si se cambian las claves, hay que volver a activar los avisos en cada navegador.

## Enlaces de invitación

`/i/CODIGO` es la página que se comparte. Ofrece abrir la app, abrir la web (si está `CORS_ALLOWED_ORIGINS`) y descargarla de Google Play (si está `STORE_URL`). No dice nada del grupo, y el código caduca a las 12 horas.

## Gastos que se repiten

`RecurringExpenseWorker` mira cada media hora si toca añadir alguno (`recurring_expenses`). Si el servidor ha estado parado, añade los que falten. Si alguien del reparto deja el grupo, el gasto deja de repetirse.
