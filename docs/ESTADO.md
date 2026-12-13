# NavBie (ex Hola KTM / Rumbo390 / Chasqui) – estado del proyecto

> Contexto para retomar el trabajo en un chat nuevo. Leer esto primero; el detalle
> técnico del tablero está en `docs/TFT-390-ADV-2023.md`.
> Última actualización: 15-11-2026, app v1.20 (nombre visible: NavBie).

## Qué es

App Android propia (Kotlin, sin librerías de UI) que muestra la navegación de
Google Maps / Waze en el TFT de la moto de Enzo.

- **Moto:** KTM 390 Adventure, año modelo 2025 pero **fabricación 2023**
  (generación anterior, KTM MY RIDE clásico, Bluetooth 2.1, sin BLE). Navegación
  activada en la moto. El manual que corresponde es el 390 Adventure 2023.
- **Celular:** Samsung S24 (SM-S921B), Android 16.
- **Usuario:** no es programador de Android; explicarle simple, en español de Chile,
  directo. Prueba en la moto y manda fotos.

## Cómo funciona

1. `NavListener` (NotificationListenerService) lee la notificación de Maps/Waze.
2. `NavParser` la traduce a figura + distancia + calle + llegada (español e inglés,
   con pruebas en `app/src/test`). El Maps de Enzo solo manda
   `«350 m · Gira a la derecha hacia X | Llegada: 14:03»` (sin minutos ni km).
3. `RideService` (servicio en primer plano) arma el JSON `guidance` y lo manda por
   RFCOMM al canal MY RIDE (UUID `cc4c1fb3-482e-4389-bdeb-57b7aac889ae`).
   La moto nunca responde: solo dibuja.
4. `MainActivity`: pantalla única negra y naranja. A la vista: estado, Ajustes (inicio
   automático, batería y señal junto a la bandera, aviso GPS perdido), navegación, último
   viaje y Viajes guardados. Plegado al final: "Desarrollo" con un solo interruptor
   "Modo desarrollo con Claude" (= puente + envíos + script en vivo) y el token.
   Desde v1.14 quedan fijos: estadísticas y navegación en el TFT siempre activas, páginas
   en Audio apagadas, registro en línea (issue #3) apagado (lo reemplaza exportar viajes).

Diseño actual en el TFT: flecha, distancia gigante, calle abreviada + llegada +
minutos `Los Aromos 14:03 (31min)`, y junto a la bandera: arriba el intercomunicador
(`I 80%`, si Android conoce su batería) y abajo celular y red (`72% 4G`).

Pantallas especiales (v1.12): símbolo + palabra gigante en `TurnDist`, sin batería ni red.

| Pantalla | Ícono | Gigante | Abajo |
|---|---|---|---|
| Al iniciar la app | — | OK (4 s) | Conectado a Rumbo390 |
| Inicio de ruta | START (pin) | GO (mínimo 3 s) | — |
| Recalculando | ruedita: RAB_SECT_2…16_RH cada 0,25 s | REC | — |
| Cuadra final | END | metros | dirección |
| Fin | END | FIN (30 s) | — |

La bandera chica junto a `ETA` es fija de la pantalla de navegación: no se puede quitar
(probado con campos apagados, omitidos, nombres extra y contenedor vacío).
Simulador web del TFT: `tools/simulador.html` (publicado como artefacto).

## Decisiones tomadas (no reabrir sin motivo)

- **Autonomía:** NO se estima; Enzo la ve en "Viaje 1" de la moto (dato real).
- **Música:** la app no toca el canal de música (YouTube Music queda libre). Las
  "páginas en la pantalla Audio" son opcionales y vienen apagadas.
- **Inicio:** manual con Iniciar, o automático si se activa el ajuste (al conectar la moto
  por Bluetooth o cuando Maps/Waze empieza a navegar). Para tener GPS en el inicio
  automático, Ubicación debe estar en "Permitir todo el tiempo".
- **Script en vivo y registro en línea:** se mantienen solo mientras dure el
  desarrollo. El **puente se mantiene** como respaldo (p. ej. si Waze falla) hasta
  cerrar todo lo demás.
- **Viajes guardados (v1.13):** cada navegación queda en `files/viajes/*.txt` con todo
  el registro (aunque no haya internet). En la app: "Viajes guardados" → elegir →
  exportar .zip → Enzo lo pasa a Claude para mejorar el lector.
- **Apagado automático (v1.20):** Ajustes → "Apagado automático": nunca / 5 / 10 / 15
  (por defecto) / 30 / 60 min sin navegar. Con el inicio automático, vuelve a partir sola.
- **GPS (v1.19):** sin posición del celular por 10 s → solo el ícono GPS se pone gris y la
  navegación sigue (Maps estima, p. ej. en el túnel de Costanera Norte). La pantalla
  "GPS perdido" sale solo si además Maps lleva 25 s sin actualizar nada.
- **Prueba en ruta 17-11-2026 (v1.18):** 2 viajes (8,9 km y 6,3 km), inicio automático OK,
  intercomunicador I 80% OK, carriles y autopista OK. Corregido en v1.19: avisos vacíos
  de Maps, "GPS perdido" falso en túnel, "Salida 11A", parpadeo del dato del intercom.
- **Formato Gen-3 / "oficial"** (`TbtGuidanceModeOn`, `GuidanceUpdate`, BLE): no
  aplica a esta moto, se probó y no hace nada.
- **Nombre:** la app se llama **NavBie** desde la v1.18 (Nav = navegación, B = batería,
  I = intercomunicador, E = energía; antes Rumbo390 y Chasqui). Solo cambia el
  nombre visible; el `applicationId` (`com.example.holaktm`) NO se cambia, para instalar
  encima y conservar token y ajustes.
- **Firma y Play Protect:** se deja para el cierre. Cambiar la firma obliga a desinstalar
  (se pierden token, ajustes y viajes guardados: exportarlos antes). La firma de release
  sola no evita el aviso de Play Protect. Verificación de desarrolladores de Google: obligatoria
  desde 30-09-2026 en Brasil, Indonesia, Singapur y Tailandia; global desde 2027. Para una app
  personal existe la cuenta de "distribución limitada" en Android Developer Console.
- No se puede: usar la franja amarilla de avisos, dibujar imágenes propias, mover
  batería/señal del teléfono a la barra inferior, leer datos de la moto por este canal.

## Herramientas de desarrollo (issues del repo como buzón)

Requieren el token de GitHub guardado en la app (fine-grained, solo este repo,
permiso Issues RW). Nunca pedirlo por chat.

| Issue | Para qué | Interruptor en la app |
|---|---|---|
| #1 | **Puente**: comentarios `CMD …` → la app responde `RESP …` | Puente con Claude (+ Permitir envíos, solo moto detenida) |
| #2 | **Script en vivo**: bloque ```js con `render(nav, phone)` y `parse(raw, nav)`; la app lo relee cada 15 s y tiene prioridad sobre el diseño fijo | Script del TFT en vivo |
| #3 | **Registro en línea**: cada 1 min sube maniobras nuevas, `⚠` problemas, `PROBLEMAS: …` y `RESUMEN viaje: …` al terminar | Enviar registro a Claude |

- Comandos del puente: `ping`, `connect`, `close`, `ktm <json>`, `restore`,
  `scan <ms> <TurnIcon|GpsIcon> A,B,C`, `send <hex>`, `read [ms]`, `devices`.
  `tools/puente.sh "<comando>"` publica y espera la respuesta.
- Copia del script en vivo: `docs/tft-ejemplo.js` (mantenerla igual al issue #2).

## Cómo se entrega una versión

1. Subir `versionCode`/`versionName` en `app/build.gradle.kts`, commit y push a `main`.
2. GitHub Actions corre las pruebas y compila (~3 min). Enzo baja el artefacto
   `NavBie-apk` desde la ejecución, y lo instala **encima** (firma fija con una llave
   propia que no está en este repo: conserva token y ajustes).
3. Play Protect bloquea la instalación (la app lee notificaciones): hay que pausar
   "Analizar apps con Play Protect", instalar y volver a activarlo.

No hay SDK de Android en el entorno de Claude: solo se puede compilar en Actions.

## Para gastar menos

- Diseño del TFT → cambiar el script del issue #2 (sin reinstalar).
- Juntar los cambios de código en una versión cada varias pruebas.
- Tras una ruta, leer del issue #3 solo `PROBLEMAS` y `RESUMEN`; no vigilar en vivo.
- Fotos solo cuando haga falta ver el tablero.

## Pendiente

1. **Probar la v1.12 en ruta**: pantallas OK/GO/REC/FIN, ruedita rápida, cuadra final,
   y las lecturas nuevas de Maps (Redirigiendo, carril izquierdo, Sal del aparcamiento).
   Ya probado en ruta (v1.11): reconexión automática, música con YouTube Music, autopista.
   Pendiente de antes: pantalla nueva, música con YouTube Music mientras se
   navega (¿sigue sonando?, ¿arriba/abajo cambian de canción?), reconexión, resumen.
2. Probar **Waze** en ruta (Enzo lo probará y comenta).
3. Probar en ruta **rotondas, autopista y recalculando** (nunca han salido en una
   ruta real; el mapeo de rotondas `salida × 4 → RAB_SECT_n_RH` es una suposición).
3. Mirar en la moto **Settings → Extra Functions** y las opciones de
   **Quick Selector** (¿existe "Navigation" como acceso rápido?).
4. **Probar en la moto** la batería del intercomunicador (v1.15+): EJEAS V6 Pro+ sí informa
   su % a Android. Se muestra arriba junto a la bandera como `I 80%`.
   Moto e intercomunicador se eligen en Ajustes → Equipos Bluetooth (v1.16); por
   defecto: moto = nombre con "KTM", intercomunicador = cualquier audífono conectado.
   Modelo de moto (v1.18): lista en Ajustes → Moto (`BikeModels.kt`); por ahora solo
   "KTM 390 Adventure (2020-2023, TFT con KTM MY RIDE)". Sumar motos solo tras probarlas.
   Pantalla de la app (v1.16): Ajustes, Último viaje, Viajes guardados y Desarrollo plegados.
   Se lee con la API oculta `getBatteryLevel` + el aviso BATTERY_LEVEL_CHANGED; si
   Android 16 bloquea la API oculta, solo llegará con los cambios de nivel.
5. Idea: marquesina (texto que se desplaza) para mensajes largos.
6. Cierre: quitar script en vivo, puente y registro; quitar Rhino; revocar el token.
