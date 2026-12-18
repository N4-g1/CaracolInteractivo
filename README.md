# Caracol Interactivo

Proyecto Android de TI3042. El celular de la educadora controla la maqueta por Bluetooth Classic. El de la directora consulta las lecturas y el historial por Wi-Fi en modo de solo lectura. Ambos usan la misma APK.

## Abrir y compilar

1. Abre esta carpeta en Android Studio con **File → Open**.
2. Usa el JDK incluido con Android Studio y el SDK **Android 17 (API 37.0)**. La app requiere Android 8.0 o superior y tiene SDK objetivo 36.
3. Acepta la sincronización de Gradle y selecciona **Run** o ejecuta **.\gradlew.bat :app:assembleDebug**. Gradle descarga la distribución y sus dependencias la primera vez.
4. Instala **app/build/outputs/apk/debug/app-debug.apk** en los dos teléfonos.

## Configurar los teléfonos

1. En el celular A selecciona **Educadora → Crear cuentas en este celular**. Crea usuarios y contraseñas diferentes para los dos roles.
2. Ingresa como educadora. Para el montaje real, vincula el HC-05 desde Ajustes y selecciónalo en **Conectar Bluetooth**. Acepta el permiso Dispositivos cercanos. Para un ensayo, pulsa **Iniciar simulación** y mueve el control de nivel.
3. Conecta ambos equipos a una red Wi-Fi con acceso entre dispositivos. En A pulsa **Compartir por Wi-Fi**. Confirma directamente con la educadora la IP y la huella que muestra A.
4. En el celular B selecciona **Directora** e ingresa sus credenciales y el texto completo **IP#huella**. Abre **Monitoreo** o **Ver historial**. El Activador está disponible en A.
5. Mantén A con la app visible durante la ejecución. Al salir de la app, A cierra ambos enlaces. Para continuar, vuelve a conectar Bluetooth y activa la opción de compartir en A. B deberá volver a autenticar su cuenta.

La aplicación identifica las lecturas de simulación. El porcentaje se deriva de un valor de 0 a 1023 y representa ruido simulado.

## Administrador y recuperación

- En el celular A, ingresa como **Educadora** y pulsa **Crear administrador**. Elige el usuario y la contraseña y guarda el código de recuperación que aparece antes de confirmar.
- El **Administrador** puede conectar el Arduino por Bluetooth, ver las lecturas y usar el **Activador**.
- Para cambiar la contraseña de **Educadora** o **Directora**, ingresa como **Administrador** en el celular A y abre **Administrar cuentas** desde **Conexión**. Selecciona la cuenta y confirma con tu contraseña de administrador.
- Si olvidas la contraseña de administrador, selecciona ese rol y pulsa **Olvidé mi contraseña**. Ingresa el código guardado y conserva el nuevo código que aparece. Al confirmar el cambio, el código anterior deja de funcionar.
- Tras dos contraseñas incorrectas para un usuario existente, la app avisa que queda un intento. El tercer fallo desactiva **Ingresar** y mantiene la cuenta bloqueada hasta su reactivación. El historial de intentos sobrevive al reinicio de la app.
- El administrador puede seleccionar **Educadora** o **Directora** en **Administrar cuentas**, confirmar su propia contraseña y pulsar **Reactivar cuenta**. La cuenta de administrador bloqueada se recupera mediante su código guardado.
- **Olvidé mi contraseña** registra un aviso en el celular A. Desde el celular B, A debe estar compartiendo por Wi-Fi y B debe tener su dirección y huella. En **Avisos de recuperación**, el Administrador solo ve la fecha y la hora de la solicitud.
- En reposo, cada contraseña tiene un verificador PBKDF2-HMAC-SHA256 con sal aleatoria, protegido con AES-GCM y Android Keystore. En tránsito, las solicitudes entre celulares usan HTTPS con verificación de la huella SHA-256 del certificado. Las cuentas se configuran en la app.

## Montaje de Arduino Uno

El montaje usa una matriz **1088AS de 16 patas** conectada al Uno. Identifica la pata 1 mediante la muesca y verifica la numeración y la polaridad de tu pieza con la [ficha técnica de la TOP-CC-1088AS-N4](https://www.makerguides.com/wp-content/uploads/2020/06/1088AS-Datasheet.pdf#page=3). Usa las patas de la matriz de la tabla y los pines del Uno indicados aquí.

| Componente | Conexión |
| --- | --- |
| Potenciómetro | Pata central a A4, extremos a 5 V y GND |
| HC-05 | TXD a D0 (RX). D1 (TX) a RXD por el divisor. GND común y alimentación según la placa del módulo |
| Zumbador piezoeléctrico pasivo | Positivo a A5 y negativo a GND |

| Señal | 1088AS, patas en orden | Arduino Uno, pines en el mismo orden |
| --- | --- | --- |
| Filas F1 a F8, cátodos | 9, 14, 8, 12, 1, 7, 2, 5 | D2, D3, D4, D5, D6, D7, D8, D9 |
| Columnas C1 a C8, ánodos | 13, 3, 4, 10, 6, 11, 15, 16 | D10, D11, D12, D13, A0, A1, A2, A3 |

Usa **2,7 kΩ en serie por columna** o **tres resistencias de 1 kΩ en serie por columna**. Un pin del Uno conduce la corriente de toda la fila activa. Si tu matriz tiene filas a ánodo, cambia `ROWS_ARE_CATHODES` a `false`. Si el zumbador es activo, cambia `PASSIVE_BUZZER` a `false`. Si requiere más corriente de la que puede entregar un pin, usa una etapa con transistor.

Cada cuadro de la animación tiene ocho bytes, uno por fila. En cada byte el bit 7 corresponde a C1 y el bit 0 a C8. Un bit en `1` enciende ese LED con la polaridad adecuada. Al encender el Uno se muestra el caparazón.

El HC-05 usa **9600 baudios en modo de datos**. Conecta **1 kΩ** entre D1 y el nodo de RXD y **2 kΩ** entre ese nodo y GND. D0 y D1 también se usan para cargar el sketch por USB. Con el Uno apagado, desconecta los dos cables de señal del HC-05 antes de cargar **firmware/CaracolArduino/CaracolArduino.ino** con la placa **Arduino Uno** seleccionada. Apaga el Uno antes de volver a conectarlos.

La alerta se muestra en la matriz y en la app. Al iniciar o tras tres segundos sin pulso válido, el Arduino muestra el caparazón y silencia el zumbador. El firmware vuelve a operar después de **INICIO** y responde **LISTO**. Durante la operación usa **H** para el pulso y muestreo, **E,id** o **M,id** para las acciones, **A,id,resultado** para la confirmación y **T,secuencia,entrada,oculto,alerta,armado** para el estado.

Durante una sesión visible de la educadora, la app reintenta Bluetooth después de 1, 2, 4, 8 y hasta 15 segundos. El Uno guarda las últimas 32 lecturas, una por segundo, mientras está desarmado. Tras rearmarse, envía hasta una lectura pendiente por pulso como **B,secuencia,entrada,antigüedad_ms**. La app incorpora esas lecturas al historial sin reemplazar el estado en vivo. El búfer del Uno es volátil y cada trama se retira al enviarla por UART, sin acuse de persistencia.

El segundo Android sincroniza una copia privada del historial de la educadora mientras dura la sesión autenticada por HTTPS. Si la red se corta, **Ver historial** puede mostrar la última copia guardada. Ambos almacenamientos conservan hasta 300 lecturas.

## Estructura

- **MainActivity.kt** y **ScreenUi.kt** implementan acceso, navegación y pantallas con controles Material nativos.
- **DataStore.kt** contiene SQLite, verificación de contraseñas con PBKDF2 y cifrado AES-GCM mediante Android Keystore. SQLite retiene las últimas 300 lecturas y la vista consulta hasta 30.
- **BluetoothIo.kt** implementa el enlace RFCOMM y los pulsos de actividad.
- **LocalNetwork.kt** ofrece autenticación y consulta por HTTPS local. Verifica la huella SHA-256 del certificado de A y usa tokens de sesión temporales. El servidor publica solo lectura.
- **firmware/** contiene el firmware de la maqueta y su estado seguro.

## Validación para la exposición

| Prueba | Resultado esperado |
| --- | --- |
| Login correcto y tres contraseñas incorrectas | Se respeta el rol, se advierte tras el segundo fallo y se bloquea la cuenta tras el tercero hasta su reactivación |
| Dos Android, misma red | B recibe lecturas y consulta el historial. Solo A envía órdenes |
| Huella incorrecta | B rechaza el enlace HTTPS antes de autenticarse |
| Perilla por debajo y por encima del umbral | El estado automático cambia y Mostrar se rechaza con nivel alto |
| Corte Bluetooth o reinicio de Arduino | Caparazón en la matriz y zumbador silenciado. El control se recupera tras el rearme |
| Corte Wi-Fi en B | Los datos se marcan como desactualizados y A mantiene el control Bluetooth |

Captura únicamente cuentas de prueba y datos de la maqueta al documentar la exposición.

## Demostración serial en Tinkercad

Abre el [circuito de alerta](https://www.tinkercad.com/things/1eBrsMlcKzo/editel). El potenciómetro del simulador usa A0, el LED D7 y el piezo D8. Pega **firmware/CaracolTinkercad/CaracolTinkercad.ino** en **Code → Text**. Inicia la simulación y abre el **Serial Monitor**. Envía **INICIO**, después **H** y prueba **E,1** o **M,2**. El monitor reemplaza al HC-05 en esta demostración. Deja pasar tres segundos sin **H** para comprobar el estado seguro.
