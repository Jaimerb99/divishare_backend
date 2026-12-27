# Pendiente de corregir

## La sesión se cierra sola con mala conexión

- **Anotado:** 23/12/2026
- **Gravedad:** alta. El usuario acaba en la pantalla de inicio de sesión sin haber hecho nada.
- **Estado:** corregido en el código el 24/12/2026 (backend y app). Falta desplegar el backend y publicar la app.

### Qué pasa

1. La app pide renovar la sesión (`POST /users/refresh`).
2. El servidor guarda el refresh token nuevo y borra el anterior.
3. La respuesta se pierde: se corta la conexión o el sistema cierra la app.
4. La app sigue con el token anterior. Al volver a usarlo, el servidor responde 401.
5. La app entiende que la sesión ya no vale y la borra.

Ocurre lo mismo por otros tres caminos:

- Si la base de datos falla al **comprobar** el token, se devuelve `false` y sale un 401, cuando debería ser un 500 para que la app lo reintente.
- Si falla al **buscar la cuenta** (`getUserIdByEmail`), se devuelve `null` y también sale un 401.
- Si falla al **guardar** el token nuevo, el error solo se registra. La app recibe un token que no está guardado y la siguiente renovación falla.

### Dónde está

| Fichero | Qué mirar |
|:--|:--|
| `src/main/kotlin/services/UserService.kt` | `saveRefreshToken` (línea 217) y `validateRefreshToken` (línea 249) |
| `src/main/kotlin/routes/UserRoutes.kt` | `post("/refresh")` (línea 148) |
| `src/main/kotlin/db/UsersTable.kt` | `RefreshTokensTable` |
| App: `DiviShareKmp/composeApp/src/commonMain/kotlin/com/jrb/divishare/data/remote/ApiClientFactory.kt` | `requestTokenRefresh`: borra la sesión al recibir un 401 |

### Cómo corregirlo

1. Añadir a `refresh_tokens` las columnas `previous_token` (admite nulo) y `renewed_at` (por defecto 0). Van también en `db/factory/DatabaseFactory.kt`, junto a los otros `ALTER TABLE … ADD COLUMN IF NOT EXISTS`, para que lleguen a la base de datos que ya existe.
2. Al renovar, guardar como anterior el token con el que se ha hecho la petición.
3. Dar por bueno el último token o el anterior. El anterior vale hasta que el dispositivo usa el nuevo, con un máximo de 72 horas.
4. Quitar los `try/catch` de `saveRefreshToken`, `validateRefreshToken` y `getUserIdByEmail`, para que un fallo de la base de datos sea un 500 y no un 401. `saveRefreshToken` también se usa al iniciar sesión: comprobar que ahí el error se trata bien.
5. En la app, envolver la renovación en `withContext(NonCancellable)`, como hace KronoTurns. Ahora, salir de una pantalla a mitad de la renovación puede provocar el mismo fallo.

### De paso, en el mismo código

El refresh token se guarda **tal cual** en la base de datos. KronoTurns guarda solo su hash (`TokenManager.hashed` y `TokenManager.matches`). Conviene hacer lo mismo aquí: quien leyera esa tabla podría entrar en las cuentas. Al cambiarlo, los tokens ya guardados dejan de valer y todos tendrán que iniciar sesión una vez, salvo que se conviertan a hash en la migración.

### Cómo comprobarlo

- Renovar dos veces seguidas con el mismo token: las dos deben responder 200.
- Usar el token nuevo y después el primero: el primero debe responder 401.
- Usar el anterior pasadas 72 horas: 401.
- Cerrar sesión: no debe valer ninguno de los dos.
- Con la base de datos parada: 500, no 401.
- Revisar `src/test/kotlin/routes/UserRoutesTest.kt`: si alguna prueba exige que el token anterior deje de valer al instante, hay que cambiarla.
