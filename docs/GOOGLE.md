# Entrar con Google

El botón "Continuar con Google" de la app. **Mientras no pongas las dos claves, no sale** y todo sigue como estaba.

## Ponerlo en marcha

1. Entra en [console.cloud.google.com](https://console.cloud.google.com) y crea un proyecto llamado DiviShare.
2. Abre **Google Auth Platform**. Pon el nombre de la app, tu correo y, en público, **Externo**.
3. En **Clientes**, crea uno de tipo **Aplicación web**. En *URI de redireccionamiento autorizados* escribe exactamente:
   - `https://divishare.duckdns.org/users/google/back`
   - `http://localhost:8080/users/google/back`, para probar en tu ordenador.
4. Copia el ID y el secreto en el `.env`, el del servidor y el tuyo:
   ```
   GOOGLE_CLIENT_ID=….apps.googleusercontent.com
   GOOGLE_CLIENT_SECRET=…
   ```
5. En **Desarrollo de la marca**, pon la página principal `https://divishare.duckdns.org` y la política de privacidad `https://divishare.duckdns.org/legal/privacidad`. En dominios autorizados, `divishare.duckdns.org`. Sin logotipo: obliga a pasar una revisión.
6. En **Público**, publica la app. Si se queda en pruebas, solo entran las cuentas que apuntes ahí a mano. Solo se piden el nombre, el correo y la foto.
7. En el servidor: `docker compose up -d --no-deps api`.

Si Google dice `redirect_uri_mismatch`, la dirección del paso 3 no es idéntica: `PUBLIC_URL` más `/users/google/back`.

## Cómo funciona

El mismo camino en todos los dispositivos, sin librerías de Google en la app:

1. La app pide empezar (`POST /users/google/start`) y recibe una dirección y un **vale**, que se guarda.
2. Se abre el navegador, la persona elige su cuenta y Google vuelve al servidor.
3. El servidor pregunta a Google quién es y devuelve el navegador a la app con un **código** de un solo uso.
4. La app cambia el vale y el código por una sesión normal (`POST /users/google/finish`). Uno sin el otro no sirve: un enlace enviado a otra persona no abre la sesión de quien lo envió.

| Dispositivo | Cómo vuelve |
|:--|:--|
| Android | `divishare://google`, declarada en `AndroidManifest.xml` |
| Ordenador | Una dirección del propio ordenador, abierta solo mientras espera |
| Web | `google.html`, en la misma pestaña |
| iPhone | No se ofrece en la app: Apple obliga a ofrecer también "Iniciar sesión con Apple" |

## Las cuentas

- **Nueva:** se crea con el nombre y el correo de Google, sin contraseña y sin código.
- **La foto de Google** se copia a Cloudinary al entrar, solo si la cuenta no tiene ninguna.
- **Con ese correo ya hay una cuenta:** pide su contraseña una vez y quedan unidas. Desde entonces valen las dos formas.
- **Quien solo tiene Google** puede ponerse contraseña con "¿Has olvidado tu contraseña?". Es lo que necesita para entrar desde un iPhone.
- **Si cambia su correo en Google,** sigue entrando en la misma cuenta: lo que cuenta es su identificador (`user_identities`), no el correo.
