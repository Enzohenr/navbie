# NavBie

App Android que muestra la navegación de Google Maps en la pantalla TFT de una
**KTM 390 Adventure** con KTM MY RIDE clásico (Waze se supone que funciona nunca lo probé 😅).
Junto a la flecha y la distancia, el tablero muestra la hora de llegada, los minutos
que faltan, la batería del celular y la del intercomunicador.

> Proyecto personal, hecho y probado en una sola moto. No está afiliado a KTM ni a
> EJEAS, ni cuenta con su aprobación. Las marcas son de sus dueños y se nombran solo
> para decir con qué funciona.

## Cómo funciona

1. `NavListener` lee la notificación de navegación de Google Maps o Waze.
2. `NavParser` la traduce a flecha, distancia, calle y hora de llegada (español e
   inglés, con pruebas en `app/src/test`).
3. `RideService` arma el mensaje y lo manda por Bluetooth clásico (RFCOMM) al canal de
   KTM MY RIDE. La moto no responde: solo dibuja lo que recibe.
4. `MainActivity` es la pantalla de la app: estado, ajustes, viajes guardados.

El detalle del tablero (campos, tamaños, caracteres y flechas que acepta) está en
[docs/TFT-390-ADV-2023.md](docs/TFT-390-ADV-2023.md). Se mapeó probando contra la
propia moto; no usa código ni archivos de KTM.

## Con qué funciona

- KTM 390 Adventure de segunda generación (2020-2023) 
  (Bluetooth 2.1, sin BLE). Las motos con el sistema nuevo de KTM no sirven.
- Android 8 o más nuevo. Probado en Android 16.
- Intercomunicador opcional: si Android conoce su batería, se muestra como `I 80%`.

## Compilar e instalar

No hace falta Android Studio: GitHub Actions corre las pruebas y compila el APK en cada
push (`.github/workflows/build.yml`). El APK queda como artefacto `NavBie-apk` de la
ejecución.

Para compilar en tu computador: `gradle testDebugUnitTest assembleDebug` con JDK 17.

La app lee notificaciones, así que Play Protect puede advertir al instalarla.

## Herramientas

- `tools/simulador.html`: simulador del TFT en el navegador, para probar diseños sin
  la moto.
- `docs/tft-ejemplo.js`: ejemplo del script de diseño que la app puede cargar en modo
  desarrollo.
- `docs/ESTADO.md`: bitácora del proyecto y decisiones tomadas.

## Seguridad al manejar

La app está pensada para no tocar el celular en ruta. No la configures mientras manejas.

## Licencia

[MIT](LICENSE)
