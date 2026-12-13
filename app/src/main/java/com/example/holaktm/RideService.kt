package com.example.holaktm

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.BatteryManager
import android.telephony.TelephonyManager
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Servicio principal de NavBie (corre en segundo plano):
 *  1. Navegación: recibe las indicaciones de Google Maps / Waze (NavListener)
 *     y las dibuja en la pantalla de navegación del TFT por el canal MY RIDE.
 *     No toca la música: YouTube Music, Spotify, etc. siguen normales.
 *  2. Estadísticas de viaje (opcional): resumen al terminar cada navegación.
 *  3. Páginas en la pantalla Audio (opcional): se hace pasar por reproductor.
 *  4. Desarrollo (opcional): puente con Claude, script en vivo y registro en
 *     línea, usando issues de GitHub como buzón.
 */
class RideService : Service(), LocationListener {

    companion object {
        const val ACTION_STOP = "stop"
        const val ACTION_APPLY = "apply" // releer ajustes (puente on/off)
        const val EXTRA_AUTO = "auto"    // motivo del inicio automático
        const val PREFS = "ride"
        const val REPO = "Enzohenr/hola-ktm"
        /** Solo se obedecen comandos escritos por el dueño del repo (si el repo es público, cualquiera puede comentar). */
        const val OWNER = "Enzohenr"
        const val ISSUE = 1
        private const val CHANNEL = "ride"
        private const val NOTIF_ID = 1
        /** Devuelve la pantalla a la moto (todo apagado salvo el ícono GPS). */
        private const val SPIN_MS = 250L
        private const val GPS_LOST_MS = 10_000L
        private const val MAPS_FROZEN_MS = 25_000L
        private const val GO_MIN_MS = 3_000L
        private const val FIN_HOLD_MS = 30_000L
        private const val OK_HOLD_MS = 4_000L
        private const val RESTORE_JSON = """{"UiContext":"default","UpdateUI":{""" +
            """"TurnRoad":{"Text":"","Visibility":"off"},"TurnDist":{"Text":"","Visibility":"off"},""" +
            """"TurnDistUnit":{"Text":"","Visibility":"off"},"TurnIcon":{"Image":"UNDEFINED","Visibility":"off"},""" +
            """"GpsIcon":{"Image":"GPS","Visibility":"full"},"Dist2Target":{"Text":"","Visibility":"off"},""" +
            """"ETA":{"Text":"","Visibility":"off"},"TurnInfo":{"Text":"","Visibility":"off"},""" +
            """"NotificationText":{"Text":"","Visibility":"off"},"NotificationIcon":{"Visibility":"off"}}}"""
        private val KTM_UUID: UUID = UUID.fromString("cc4c1fb3-482e-4389-bdeb-57b7aac889ae")

        @Volatile var running = false
        @Volatile var bridgeOn = false
        @Volatile var currentText = ""
        @Volatile var devStatusText = "apagado"
        private val logLines = ArrayDeque<String>()

        /** Líneas pendientes de subir al issue #3 (registro en línea). */
        val uploadQueue = java.util.concurrent.ConcurrentLinkedQueue<String>()

        /**
         * Registro local (pantalla de la app). Con upload = false la línea NO se sube
         * al issue #3: el registro en línea lleva solo lo útil (maniobras nuevas,
         * problemas y resúmenes), no cada cambio de distancia.
         */
        fun log(s: String, upload: Boolean = true) = synchronized(logLines) {
            val t = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            logLines.addFirst("$t $s")
            while (logLines.size > 80) logLines.removeLast()
            if (upload && uploadQueue.size < 2000) uploadQueue.add("$t $s")
            TripStore.append("$t $s")
        }

        /** Problemas de la navegación en curso; se listan juntos al terminar el viaje. */
        private val problems = LinkedHashSet<String>()

        fun problem(s: String) {
            log("⚠ $s")
            synchronized(problems) { if (problems.size < 20) problems.add(s.take(100)) }
        }
        fun logText(): String = synchronized(logLines) { logLines.joinToString("\n") }
    }

    private val pages = listOf("Hora", "Parcial", "Altitud", "Vel. prom")
    private val locale = Locale("es", "CL")

    private lateinit var session: MediaSession
    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())

    private var page = 0
    private var flashText: Pair<String, String>? = null
    private var flashUntil = 0L
    private var lastShown = ""

    private var tripKm = 0.0
    private var movingKm = 0.0
    private var movingMs = 0L
    private var altitude: Double? = null
    private var lastLoc: Location? = null
    @Volatile private var lastFix: Location? = null // último dato GPS, aunque sea impreciso

    // Viaje con navegación (para el resumen)
    @Volatile private var tripActive = false
    private var tripStart = 0L
    @Volatile private var tripNavKm = 0.0
    @Volatile private var tripNavMovingMs = 0L
    @Volatile private var tripMaxKmh = 0.0
    private var tripManeuvers = 0
    private var tripBatStart: String? = null
    private var tripLastKey = ""
    private var lastSave = 0L

    private var track: AudioTrack? = null
    private var silenceThread: Thread? = null
    @Volatile private var playing = false

    // Navegación → TFT
    private val tftExec = Executors.newSingleThreadExecutor()
    @Volatile private var navActive = false
    private var navSession = false
    private var lastNavKey = ""
    private var lastDistText = ""
    private var lastKmBucket = -1
    private var lastNavSend = 0L
    private var nextConnectTry = 0L

    // Modo desarrollo: script JS leído desde el issue #2 (solo en tftExec)
    private var devScope: org.mozilla.javascript.Scriptable? = null
    private var devStamp = ""
    @Volatile private var devGen = 0
    private var devStatus: String
        get() = devStatusText
        set(v) { devStatusText = v }

    /** true mientras ESTA instancia del servicio está viva (los hilos la revisan). */
    @Volatile private var alive = false
    @Volatile private var devPolling = false
    private var locationOn = false

    @Volatile private var bridgeGen = 0
    private var sock: BluetoothSocket? = null
    private val rx = StringBuilder()
    private var rxT0 = 0L

    private var tickCount = 0
    private val tick = object : Runnable {
        override fun run() {
            render()
            if (++tickCount % 60 == 0) statusLine()
            if (tickCount % 30 == 0) refreshIntercom()
            if (tickCount % 15 == 0 && idleExpired()) {
                log("Apagado automático: ${idleMinutes()} min sin navegar")
                stopSelf(); return
            }
            handler.postDelayed(this, 1000)
        }
    }

    /** Una línea de estado por minuto para el registro (sin coordenadas). */
    private fun statusLine() {
        val l = lastFix
        val fresh = l != null && System.currentTimeMillis() - l.time < 10_000
        val speed = if (fresh && l!!.hasSpeed()) "${(l.speed * 3.6).roundToInt()} km/h" else "?"
        val acc = if (fresh) "±${l!!.accuracy.roundToInt()} m" else "sin GPS reciente"
        log(upload = false, s = "ESTADO vel $speed, GPS $acc, bat ${batteryText() ?: "?"}, canal ${if (sock?.isConnected == true) "abierto" else "cerrado"}, " +
            "nav ${if (navActive) "activa" else "no"}, script ${devStatus.take(30)}")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        TripStore.init(filesDir)
        tripKm = prefs.getFloat("trip", 0f).toDouble()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "NavBie", NotificationManager.IMPORTANCE_LOW)
        )
        session = MediaSession(this, "HolaKTM").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onSkipToNext() { log("BOTÓN siguiente"); next() }
                override fun onSkipToPrevious() { log("BOTÓN anterior"); prev() }
                override fun onPlay() { log("BOTÓN centro"); action() }
                override fun onPause() { log("BOTÓN centro"); action() }
            })
            isActive = false // solo se activa con las "páginas en Audio" (ver applyPagesPref)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (!running) {
            begin()
            intent?.getStringExtra(EXTRA_AUTO)?.let { log("Inicio automático: $it") }
            if (!getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(packageName))
                problem("Batería con restricciones: Android puede cerrar la app en ruta")
        }
        applyPagesPref()
        applyLocationPref()
        applyBridgePref()
        startDevPoller()
        return START_STICKY
    }

    private fun begin() {
        running = true
        alive = true
        startForegroundCompat(buildNotification("NavBie", "Navegación lista"))
        handler.post(tick)
        NavListener.onUpdate = { info -> tftExec.execute { onNav(info) } }
        startDevPoller()
        startUploader()
        NavListener.last?.let { info -> tftExec.execute { onNav(info) } }
        tftExec.execute { showConnected() }
        startIntercom()
        handler.postDelayed(gpsWatch, 2_000)
        log("Servicio iniciado")
    }

    // =====================================================================
    // Páginas en el TFT
    // =====================================================================

    private fun pageText(): Pair<String, String> {
        return when (page) {
            0 -> "Hora" to SimpleDateFormat("HH:mm", locale).format(Date())
            1 -> "Parcial" to String.format(locale, "%.1f km", tripKm)
            2 -> "Altitud" to (altitude?.let { "${it.roundToInt()} m" } ?: "sin GPS")
            else -> "Vel. prom" to
                if (movingMs > 60_000) "${(movingKm / (movingMs / 3_600_000.0)).roundToInt()} km/h" else "--"
        }
    }

    private fun next() { page = (page + 1) % pages.size; flashText = null; render() }
    private fun prev() { page = (page - 1 + pages.size) % pages.size; flashText = null; render() }

    private fun action() {
        when (page) {
            1 -> { tripKm = 0.0; flash("Parcial", "reseteado") }
            3 -> { movingKm = 0.0; movingMs = 0; flash("Promedio", "reseteado") }
            else -> flash(pages[page], "sin accion")
        }
        save()
        setPlaying()
    }

    private fun flash(title: String, text: String, ms: Long = 2500) {
        flashText = title to text
        flashUntil = System.currentTimeMillis() + ms
        render()
    }

    /**
     * "Páginas en Audio": la app se hace pasar por reproductor de música para
     * escribir en la pantalla Audio del TFT y recibir los botones del manubrio.
     * Mientras está activo le quita el lugar a Spotify/YouTube Music, por eso
     * viene APAGADO: la navegación no lo necesita (va por el canal de KTM).
     */
    private fun pagesOn() = prefs.getBoolean("pages", false)

    private fun applyPagesPref() {
        if (pagesOn() && !playing) {
            startSilence()
            session.isActive = true
            setPlaying()
            lastShown = ""
            log("Páginas en Audio: activadas (la música queda en pausa)")
        } else if (!pagesOn() && playing) {
            stopSilence()
            session.isActive = false
            currentText = ""; lastShown = ""
            getSystemService(NotificationManager::class.java)
                .notify(NOTIF_ID, buildNotification("NavBie", "Navegación lista"))
            log("Páginas en Audio: apagadas (música libre)")
        }
    }

    private fun render() {
        if (!pagesOn()) return
        val (t, a) = flashText?.takeIf { System.currentTimeMillis() < flashUntil } ?: pageText()
        val shown = "$t\n$a"
        if (shown == lastShown) return
        lastShown = shown
        currentText = shown
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, t)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, a)
                .build()
        )
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(t, a))
    }

    private fun setPlaying() {
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
                )
                .setState(PlaybackState.STATE_PLAYING, 0L, 1f)
                .build()
        )
    }

    // =====================================================================
    // GPS
    // =====================================================================

    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun statsOn() = prefs.getBoolean("stats", true)

    /** El GPS solo se usa para estadísticas y páginas: si no hacen falta, queda apagado (ahorra batería). */
    private fun applyLocationPref() {
        val want = statsOn() || pagesOn() || prefs.getBoolean("gpslost", true)
        val lm = getSystemService(LocationManager::class.java)
        if (want && !locationOn) {
            if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) { log("Sin permiso de ubicación"); return }
            try {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
                locationOn = true
            } catch (_: Exception) { }
        } else if (!want && locationOn) {
            lm.removeUpdates(this)
            locationOn = false; lastFix = null; lastLoc = null
        }
    }

    override fun onLocationChanged(loc: Location) {
        if (loc.hasAltitude()) altitude = loc.altitude
        lastFix = loc
        if (loc.accuracy > 25f) return
        if (tripActive && loc.hasSpeed()) tripMaxKmh = maxOf(tripMaxKmh, loc.speed * 3.6)
        val prevLoc = lastLoc
        lastLoc = loc
        if (prevLoc == null) return
        val meters = prevLoc.distanceTo(loc)
        val dtMs = loc.time - prevLoc.time
        val moving = loc.hasSpeed() && loc.speed > 1.5f
        if (dtMs in 1..30_000 && moving && meters / (dtMs / 1000.0) < 70) {
            val km = meters / 1000.0
            tripKm += km; movingKm += km; movingMs += dtMs
            if (tripActive) { tripNavKm += km; tripNavMovingMs += dtMs }
        }
        if (System.currentTimeMillis() - lastSave > 30_000) save()
    }

    private fun save() {
        lastSave = System.currentTimeMillis()
        prefs.edit().putFloat("trip", tripKm.toFloat()).apply()
    }

    // =====================================================================
    // Puente con Claude (issue de GitHub como buzón)
    // =====================================================================

    private fun applyBridgePref() {
        val want = prefs.getBoolean("bridge", false) && prefs.getString("token", "").orEmpty().isNotBlank()
        if (want && !bridgeOn) startBridge()
        if (!want && bridgeOn) stopBridge()
    }

    private fun startBridge() {
        bridgeOn = true
        val gen = ++bridgeGen
        Thread {
            try {
                val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                    .apply { timeZone = TimeZone.getTimeZone("UTC") }
                val since = fmt.format(Date(System.currentTimeMillis() - 120_000))
                var lastId = fetchComments(since).maxOfOrNull { it.getLong("id") } ?: 0L
                post("RESP inicio\n```\nPuente activo (v${version()}). Envíos ${writesText()}.\n```")
                log("Puente activo")
                var errors = 0
                while (bridgeOn && gen == bridgeGen) {
                    try {
                        for (c in fetchComments(since)) {
                            val id = c.getLong("id")
                            if (id <= lastId) continue
                            lastId = id
                            val who = c.optJSONObject("user")?.optString("login").orEmpty()
                            if (!who.equals(OWNER, ignoreCase = true)) continue
                            // solo la primera línea: GitHub puede agregar un pie al comentario
                            val body = c.getString("body").trim().lineSequence().first().trim()
                            if (!body.startsWith("CMD ")) continue
                            val cmd = body.removePrefix("CMD ").trim()
                            log("Claude> $cmd")
                            val out = try { exec(cmd) } catch (e: Exception) {
                                "ERROR ${e.javaClass.simpleName}: ${e.message}"
                            }
                            log(out.lineSequence().first().take(80))
                            post("RESP $id\n```\n$out\n```")
                        }
                        errors = 0
                    } catch (e: Exception) {
                        errors++
                        log("Puente: error de red (${e.message?.take(60)})")
                        if (errors > 20) throw e
                    }
                    Thread.sleep(2500)
                }
            } catch (e: Exception) {
                log("Puente detenido: ${e.message?.take(80)}")
                if (gen == bridgeGen) bridgeOn = false
            }
        }.start()
    }

    private fun stopBridge() {
        bridgeOn = false
        bridgeGen++
        closeKtm()
        log("Puente apagado")
    }

    private fun writesText() = if (prefs.getBoolean("writes", false)) "PERMITIDOS" else "bloqueados"

    private fun exec(cmd: String): String {
        val parts = cmd.split(" ", limit = 2)
        val arg = parts.getOrElse(1) { "" }.trim()
        return when (parts[0].lowercase()) {
            "ping" -> "pong v${version()}. Canal KTM: ${if (sock?.isConnected == true) "abierto" else "cerrado"}. " +
                "Envíos: ${writesText()}. TFT: ${currentText.replace("\n", " / ")}"
            "devices" -> devices()
            "connect" -> connectKtm()
            "read" -> { Thread.sleep(arg.toLongOrNull()?.coerceIn(0, 20_000) ?: 0); drainRx() }
            "send" -> send(arg)
            "close" -> { closeKtm(); "canal cerrado" }
            "ktm" -> ktmSend(arg)
            "restore" -> ktmSend(RESTORE_JSON)
            "scan" -> scan(arg)
            "tft" -> {
                val p = arg.split("|", limit = 2)
                val l1 = p[0].trim(); val l2 = p.getOrElse(1) { "" }.trim()
                handler.post { flash(l1, l2, 15_000) }
                "TFT 15 s: \"$l1\" / \"$l2\""
            }
            else -> "comandos: ping | devices | connect | read [ms] | send <hex> | close | tft <l1>|<l2> | ktm <json> | restore | scan <ms> <TurnIcon|GpsIcon> N1,N2,..."
        }
    }

    private fun btAdapter() = getSystemService(BluetoothManager::class.java).adapter

    private fun btAllowed() = Build.VERSION.SDK_INT < 31 || has(Manifest.permission.BLUETOOTH_CONNECT)

    private fun devices(): String {
        if (!btAllowed()) return "falta permiso Dispositivos cercanos"
        return btAdapter().bondedDevices.joinToString("\n") { d ->
            "${d.name} [${d.address}] tipo=${d.type}\n  " +
                (d.uuids?.joinToString("\n  ") { it.uuid.toString() } ?: "(sin uuids)")
        }
    }

    private fun connectKtm(): String {
        if (!btAllowed()) return "falta permiso Dispositivos cercanos"
        if (sock?.isConnected == true) return "ya estaba abierto"
        val bt = btAdapter()
        val bike = bt.bondedDevices.firstOrNull { Devices.isBike(this, it) }
            ?: return "no hay moto KTM emparejada"
        bt.cancelDiscovery()
        val s = bike.createRfcommSocketToServiceRecord(BikeModels.current(this).channel)
        val t = System.currentTimeMillis()
        s.connect()
        sock = s
        rxT0 = System.currentTimeMillis()
        Thread { readLoop(s) }.start()
        log("CANAL KTM conectado (${System.currentTimeMillis() - t} ms)")
        return "CONECTADO a ${bike.name} en ${System.currentTimeMillis() - t} ms"
    }

    private fun readLoop(s: BluetoothSocket) {
        val buf = ByteArray(2048)
        try {
            val input: InputStream = s.inputStream
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                val b = buf.copyOf(n)
                synchronized(rx) {
                    rx.append("+%.2fs RX %d: %s | %s\n".format(
                        (System.currentTimeMillis() - rxT0) / 1000.0, n, hex(b), ascii(b)))
                }
            }
        } catch (_: Exception) { }
        synchronized(rx) { rx.append("(canal cerrado)\n") }
        if (sock === s) closeKtm() // la moto se apagó o se alejó
        if (navActive && alive) {
            problem("Canal KTM cerrado en plena navegación")
            scheduleReconnect()
        } else log("CANAL KTM cerrado")
    }

    @Volatile private var reconnecting = false

    /**
     * Reintenta volver al TFT mientras siga la navegación. Antes solo se reconectaba
     * cuando Maps cambiaba la maniobra o la distancia, así que detenido (o en una
     * recta larga) la pantalla no volvía nunca. onNav limita los intentos a 1 cada 15 s.
     */
    private fun scheduleReconnect() {
        if (reconnecting || !alive) return
        reconnecting = true
        handler.postDelayed({
            if (!alive) { reconnecting = false; return@postDelayed }
            tftExec.execute {
                reconnecting = false
                val info = NavListener.last
                if (info == null || !navActive || sock?.isConnected == true) return@execute
                lastNavKey = "" // fuerza reenviar la indicación completa
                onNav(info)
                if (sock?.isConnected == true) log("Navegación recuperada en el TFT")
                else scheduleReconnect()
            }
        }, 5_000)
    }

    private fun drainRx(): String = synchronized(rx) {
        val s = rx.toString(); rx.setLength(0); s.ifEmpty { "(sin datos recibidos)" }
    }

    private fun send(hexStr: String): String {
        if (!prefs.getBoolean("writes", false)) return "BLOQUEADO: activa 'Permitir envíos' en el celular"
        val s = sock ?: return "canal cerrado: usa connect primero"
        val clean = hexStr.replace(" ", "")
        if (clean.isEmpty() || clean.length % 2 != 0 || clean.length > 512 ||
            !clean.all { it in "0123456789abcdefABCDEF" }) return "hex inválido (máx 256 bytes)"
        val bytes = clean.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        s.outputStream.write(bytes)
        s.outputStream.flush()
        log("ENVIADO a la moto: ${bytes.size} bytes")
        Thread.sleep(1500)
        return "TX ${bytes.size}: ${hex(bytes)}\n" + drainRx()
    }

    /**
     * Envía un mensaje JSON al TFT por el canal MY RIDE.
     * La app pone el MsgId (contador que siempre sube) y el encabezado:
     * [largo uint32 big-endian][tipo 0x01][JSON utf-8], largo = JSON + 1.
     */
    private fun ktmSend(json: String, internal: Boolean = false): String {
        if (!internal && !prefs.getBoolean("writes", false)) return "BLOQUEADO: activa 'Permitir envíos' en el celular"
        if (sock?.isConnected != true) {
            val c = connectKtm()
            if (!c.startsWith("CONECTADO") && !c.startsWith("ya")) return c
        }
        val obj = JSONObject(json)
        val ctx = obj.optString("UiContext", "default")
        val seq = prefs.getInt("seq", 10) + 1
        prefs.edit().putInt("seq", seq).apply()
        // Si el mensaje ya trae MsgId (formato "oficial" de pruebas), se respeta
        if (!obj.has("MsgId")) obj.put("MsgId", if (ctx == "guidance") "gon#$seq" else "Restore#$seq")
        val body = obj.toString().toByteArray(Charsets.UTF_8)
        if (body.size > 16_000) return "mensaje demasiado grande"
        val len = body.size + 1
        val frame = byteArrayOf(
            (len ushr 24).toByte(), (len ushr 16).toByte(), (len ushr 8).toByte(), len.toByte(), 0x01
        ) + body
        val out = sock!!.outputStream
        val t0 = System.currentTimeMillis()
        out.write(frame); out.flush()
        val dt = System.currentTimeMillis() - t0
        if (dt > 500) problem("Demora de $dt ms al enviar al TFT")
        if (internal) return "OK" // navegación: sin esperas, el TFT nunca responde
        log("TFT <- $ctx #$seq (${frame.size} bytes)")
        Thread.sleep(800)
        return "OK $ctx MsgId=#$seq (${frame.size} bytes)\n" + drainRx()
    }

    /**
     * Muestra una lista de íconos uno tras otro, con su nombre en la calle.
     * Uso: scan 1500 TurnIcon NOMBRE1,NOMBRE2,...
     */
    private fun scan(arg: String): String {
        val p = arg.split(" ", limit = 3)
        if (p.size < 3) return "uso: scan <ms> <TurnIcon|GpsIcon> N1,N2,..."
        val ms = (p[0].toLongOrNull() ?: 1500).coerceIn(300, 10_000)
        val field = if (p[1] == "GpsIcon") "GpsIcon" else "TurnIcon"
        val names = p[2].split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val out = StringBuilder()
        names.forEachIndexed { i, n ->
            val turnIcon = if (field == "TurnIcon") n else "GO_STRAIGHT"
            val gpsIcon = if (field == "GpsIcon") n else "GPS"
            val label = "${i + 1}/${names.size} $n"
            val json = JSONObject()
                .put("UiContext", "guidance")
                .put("UpdateUI", JSONObject()
                    .put("TurnRoad", JSONObject().put("Text", label).put("Visibility", "full"))
                    .put("TurnDist", JSONObject().put("Text", "${i + 1}").put("Visibility", "full"))
                    .put("TurnDistUnit", JSONObject().put("Text", "").put("Visibility", "off"))
                    .put("TurnIcon", JSONObject().put("Image", turnIcon).put("Visibility", "full"))
                    .put("GpsIcon", JSONObject().put("Image", gpsIcon).put("Visibility", "full"))
                    .put("Dist2Target", JSONObject().put("Text", "").put("Visibility", "off"))
                    .put("ETA", JSONObject().put("Text", "").put("Visibility", "off"))
                    .put("TurnInfo", JSONObject().put("Text", "").put("Visibility", "off"))
                    .put("NotificationText", JSONObject().put("Text", "").put("Visibility", "off"))
                    .put("NotificationIcon", JSONObject().put("Visibility", "off")))
            val r = ktmSend(json.toString())
            if (!r.startsWith("OK")) return out.append("$label: $r").toString()
            out.append("${i + 1} $n\n")
            Thread.sleep((ms - 800).coerceAtLeast(0))
        }
        return out.append("listo: ${names.size} figuras").toString()
    }

    // =====================================================================
    // Navegación (Google Maps / Waze) → pantalla de navegación del TFT
    // =====================================================================

    /**
     * Cuándo se manda (y por lo tanto se retoma la pantalla si el usuario apretó "atrás"):
     *  - maniobra o calle nueva
     *  - a menos de 1 km del giro: cada cambio de distancia
     *  - más lejos: cada vez que cambia el km entero
     */
    private fun onNav(info: NavInfo?) {
        try {
            if (info != null && !navSession) {
                TripStore.start("MAPS «${NavListener.lastRaw}»")
                gpsLost = false; navStartMs = System.currentTimeMillis()
            }
            trackTrip(info)
            if (info != null) navSession = true
            else if (navSession) {
                navSession = false
                val list = synchronized(problems) { problems.toList().also { problems.clear() } }
                log(if (list.isEmpty()) "PROBLEMAS: ninguno" else "PROBLEMAS (${list.size}):\n  - " + list.joinToString("\n  - "))
                TripStore.stop()
            }
            if (info != null) holdGen++ // cancela el "OK" o el FIN que estaban esperando
            if (info == null && finShown && prefs.getBoolean("tftnav", true)) {
                // FIN se queda 30 s en pantalla antes de devolverle el tablero a la moto
                val gen = ++holdGen
                handler.postDelayed({ tftExec.execute { if (gen == holdGen && NavListener.last == null) releaseTft() } }, FIN_HOLD_MS)
                return
            }
            if (info == null || !prefs.getBoolean("tftnav", true)) { releaseTft(); return }
            // GO se mantiene un mínimo: Maps lo cambia por la primera indicación en menos de 1 s
            val nowMs = System.currentTimeMillis()
            if (info.icon != "START" && nowMs < goUntil) {
                if (!goPending) {
                    goPending = true
                    handler.postDelayed({ tftExec.execute { goPending = false; NavListener.last?.let { onNav(it) } } }, goUntil - nowMs)
                }
                return
            }
            val meters = distMeters(info)
            val key = "${info.icon}|${info.road}"
            val distText = "${info.distValue} ${info.distUnit}"
            val kmBucket = if (meters != null && meters >= 1000) (meters / 1000).toInt() else -1
            val now = System.currentTimeMillis()
            val send = key != lastNavKey ||
                (meters != null && meters < 1000 && distText != lastDistText) ||
                (kmBucket >= 0 && kmBucket != lastKmBucket) ||
                !navActive
            if (!send) return
            // Una maniobra nueva sale al tiro; los cambios de distancia, máximo ~2 por segundo
            if (key == lastNavKey && now - lastNavSend < 500) return
            if (sock?.isConnected != true && now < nextConnectTry) return

            val json = buildNavJson(info)
            tftSummary = try {
                val ui = JSONObject(json).getJSONObject("UpdateUI")
                fun t(k: String) = ui.optJSONObject(k)?.let { o ->
                    if (o.optString("Visibility") == "off") "" else o.optString("Text", o.optString("Image"))
                } ?: ""
                "${t("TurnIcon")} ${t("TurnDist")}${t("TurnDistUnit")} | ${t("TurnRoad")} | ${t("ETA")} / ${t("Dist2Target")} | ${t("TurnInfo")}"
            } catch (_: Exception) { "?" }
            val r = ktmSend(json, internal = true)
            if (!r.startsWith("OK")) {
                nextConnectTry = now + 15_000
                problem("TFT no disponible: ${r.take(60)}")
                if (navActive) scheduleReconnect()
                return
            }
            navActive = true
            finShown = info.icon == "END" && info.distValue == null
            if (info.icon == "START" && key != lastNavKey) goUntil = now + GO_MIN_MS
            if (info.rerouting) startSpinner()
            val newManeuver = key != lastNavKey
            lastNavKey = key; lastDistText = distText; lastKmBucket = kmBucket; lastNavSend = now
            log("TFT ← ${tftSummary}", upload = newManeuver)
        } catch (e: Exception) {
            nextConnectTry = System.currentTimeMillis() + 15_000
            closeKtm()
            problem("TFT error: ${e.message?.take(60)}")
            if (navActive) scheduleReconnect()
        }
    }

    /** Devuelve la pantalla a la moto si la navegación la estaba usando. */
    private fun releaseTft() {
        finShown = false
        if (!navActive) return
        navActive = false
        lastNavKey = ""
        try { if (sock?.isConnected == true) ktmSend(RESTORE_JSON, internal = true) } catch (_: Exception) { closeKtm() }
        log("TFT devuelto a la moto")
    }

    /** Resumen legible del último mensaje mandado al TFT (para el registro). */
    @Volatile private var tftSummary = ""

    /** Lleva la cuenta del viaje y escribe un resumen al terminar la navegación. */
    private fun trackTrip(info: NavInfo?) {
        if (!statsOn()) { tripActive = false; return }
        if (info != null && !tripActive) {
            tripActive = true; tripStart = System.currentTimeMillis()
            tripNavKm = 0.0; tripNavMovingMs = 0; tripMaxKmh = 0.0; tripManeuvers = 0
            tripBatStart = batteryText(); tripLastKey = ""
            log("VIAJE iniciado")
        }
        if (info != null) {
            val key = "${info.icon}|${info.road}"
            if (key != tripLastKey && info.icon !in setOf("START", "END", "UNDEFINED", "GO_STRAIGHT")) tripManeuvers++
            tripLastKey = key
            return
        }
        if (!tripActive) return
        tripActive = false
        val min = ((System.currentTimeMillis() - tripStart) / 60_000.0).roundToInt()
        val avg = if (tripNavMovingMs > 30_000) (tripNavKm / (tripNavMovingMs / 3_600_000.0)).roundToInt() else null
        val summary = String.format(locale, "%d min · %.1f km · prom %s · máx %d km/h · %d maniobras · bat %s→%s",
            min, tripNavKm, avg?.let { "$it km/h" } ?: "--", tripMaxKmh.roundToInt(), tripManeuvers,
            tripBatStart ?: "?", batteryText() ?: "?")
        log("RESUMEN viaje: $summary")
        prefs.edit()
            .putString("lastTrip", SimpleDateFormat("dd/MM HH:mm", locale).format(Date(tripStart)) + " · " + summary)
            .apply()
    }

    private fun distMeters(i: NavInfo): Double? {
        val v = i.distValue?.replace(',', '.')?.toDoubleOrNull() ?: return null
        return when (i.distUnit) { "km" -> v * 1000; "mi" -> v * 1609; "ft" -> v * 0.3048; else -> v }
    }

    private fun field(text: String?) = JSONObject()
        .put("Text", text ?: "").put("Visibility", if (text.isNullOrBlank()) "off" else "full")

    // ---- Pantallas especiales (v1.12): símbolo + palabra gigante, sin batería ni red ----
    @Volatile private var holdGen = 0
    @Volatile private var finShown = false
    private var goUntil = 0L
    private var goPending = false
    private var spinStep = 0
    @Volatile private var spinning = false

    /** Pantalla con un ícono, una palabra gigante (máx. ~3 letras) y una línea abajo. */
    private fun specialScreen(icon: String?, big: String?, road: String? = null, gps: String = "full"): String = JSONObject()
        .put("UiContext", "guidance")
        .put("UpdateUI", JSONObject()
            .put("TurnRoad", field(road))
            .put("TurnDist", field(big))
            .put("TurnDistUnit", field(null))
            .put("TurnIcon", JSONObject().put("Image", icon ?: "UNDEFINED").put("Visibility", if (icon == null) "off" else "full"))
            .put("GpsIcon", JSONObject().put("Image", "GPS").put("Visibility", gps))
            .put("ETA", field(null))
            .put("Dist2Target", field(null))
            .put("TurnInfo", field(null))
            .put("NotificationText", field(null))
            .put("NotificationIcon", JSONObject().put("Visibility", "off")))
        .toString()

    private fun spinIcon() = "RAB_SECT_${(spinStep % 8 + 1) * 2}_RH"

    /** GO, REC y FIN. null = pantalla normal de navegación. */
    private fun specialJson(i: NavInfo): String? = when {
        i.icon == "START" -> specialScreen("START", "GO")
        gpsLost && !(i.icon == "END" && i.distValue == null) -> specialScreen("UNDEFINED", "GPS", "perdido", gps = "half")
        i.rerouting -> specialScreen(spinIcon(), "REC")
        i.icon == "END" && i.distValue == null -> specialScreen("END", "FIN")
        else -> null
    }

    // ---- Apagado automático: X minutos sin navegación → la app se apaga sola ----
    @Volatile private var lastActiveMs = System.currentTimeMillis()
    private fun idleMinutes() = prefs.getInt("idleMin", 15)
    private fun idleExpired(): Boolean {
        val min = idleMinutes()
        if (NavListener.last != null) { lastActiveMs = System.currentTimeMillis(); return false }
        return min > 0 && System.currentTimeMillis() - lastActiveMs > min * 60_000L
    }

    // ---- GPS perdido: si el celular no recibe posición, la flecha puede estar desactualizada ----
    // gpsWeak: el celular no tiene posición → ícono GPS gris, la navegación sigue (Maps estima, p. ej. en túneles).
    // gpsLost: además Maps dejó de actualizar → pantalla "GPS perdido".
    @Volatile private var gpsLost = false
    @Volatile private var gpsWeak = false
    @Volatile private var navStartMs = 0L
    private fun gpsVis() = if (gpsWeak) "half" else "full"

    private val gpsWatch = object : Runnable {
        override fun run() {
            if (!alive) return
            handler.postDelayed(this, 2_000)
            if (!prefs.getBoolean("gpslost", true) || !locationOn || !navActive || NavListener.last == null) return
            val fix = lastFix
            val age = if (fix != null) (android.os.SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos) / 1_000_000 else Long.MAX_VALUE
            val weak = if (fix == null) System.currentTimeMillis() - navStartMs > 30_000 else age > GPS_LOST_MS
            val frozen = System.currentTimeMillis() - NavListener.lastChangeMs > MAPS_FROZEN_MS
            val lost = weak && frozen
            if (weak == gpsWeak && lost == gpsLost) return
            tftExec.execute {
                if (weak != gpsWeak) log(if (weak) "GPS débil (Maps sigue estimando)" else "GPS recuperado")
                if (lost && !gpsLost) problem("GPS perdido")
                gpsWeak = weak; gpsLost = lost
                lastNavKey = "" // redibujar al tiro
                NavListener.last?.let { onNav(it) }
            }
        }
    }

    /** Ruedita: mientras Maps recalcula, la rotonda gira cambiando de salida cada 0,25 s. */
    private fun startSpinner() {
        if (spinning) return
        spinning = true
        fun step() {
            handler.postDelayed({
                tftExec.execute {
                    val info = NavListener.last
                    if (!alive || info?.rerouting != true || !navActive || sock?.isConnected != true) { spinning = false; return@execute }
                    spinStep++
                    try { ktmSend(specialScreen(spinIcon(), "REC"), internal = true) } catch (_: Exception) { spinning = false; return@execute }
                    step()
                }
            }, SPIN_MS)
        }
        step()
    }

    /** Al iniciar: "OK" gigante y "Conectado a NavBie" por unos segundos. */
    private fun showConnected() {
        if (!prefs.getBoolean("tftnav", true) || NavListener.last != null) return
        val r = try { ktmSend(specialScreen(null, "OK", "Conectado a NavBie"), internal = true) } catch (e: Exception) { "error ${e.message}" }
        if (!r.startsWith("OK")) { log("Moto no disponible al iniciar (${r.take(40)})"); closeKtm(); return }
        log("TFT ← OK Conectado a NavBie")
        val gen = ++holdGen
        handler.postDelayed({
            tftExec.execute {
                if (gen == holdGen && !navActive && sock?.isConnected == true) {
                    try { ktmSend(RESTORE_JSON, internal = true) } catch (_: Exception) { closeKtm() }
                }
            }
        }, OK_HOLD_MS)
    }

    private fun buildNavJson(i: NavInfo): String {
        specialJson(i)?.let { return it }
        if (prefs.getBoolean("dev", false) && devScope != null) {
            try {
                return scriptNavJson(i)
            } catch (e: Throwable) { // Throwable: si el motor JS falla en Android no debe botar la app
                devStatus = "error: ${e.message?.take(80)}"
                problem("Script falló, uso el diseño normal: ${e.message?.take(60)}")
            }
        }
        val road = NavParser.shortRoad(i.road)
        val corner = prefs.getBoolean("corner", true) // batería y señal junto a la bandera
        val topLine: String?
        val bottomLine: String?
        val roadLine: String?
        if (i.rerouting) {
            topLine = batteryText(); bottomLine = signalText()
            roadLine = "Recalculando..."
        } else if (corner) {
            // Junto a la bandera: batería (arriba) y señal (abajo).
            // Llegada y minutos en la línea de la calle: "Los Aromos 14:03 (31min)"
            topLine = intercomText()
            bottomLine = phoneText()
            val trip = listOfNotNull(i.eta, minutesText(i)).joinToString(" ")
            roadLine = listOfNotNull(road, trip.takeIf { it.isNotBlank() }).joinToString(" ")
        } else {
            topLine = i.eta
            bottomLine = i.remaining
            roadLine = listOfNotNull(road, listOfNotNull(batteryText(), signalText()).joinToString(" ")
                .takeIf { it.isNotBlank() }).joinToString(" ")
        }
        val icon = if (i.rerouting) "UNDEFINED" else i.icon
        return JSONObject()
            .put("UiContext", "guidance")
            .put("UpdateUI", JSONObject()
                .put("TurnRoad", field(roadLine))
                .put("TurnDist", field(if (i.rerouting) null else i.distValue))
                .put("TurnDistUnit", field(if (i.rerouting) null else i.distUnit))
                .put("TurnIcon", JSONObject().put("Image", icon).put("Visibility", "full"))
                .put("GpsIcon", JSONObject().put("Image", "GPS").put("Visibility", gpsVis()))
                .put("ETA", field(topLine))
                .put("Dist2Target", field(bottomLine))
                .put("TurnInfo", field(if (i.rerouting) "RUTA" else null))
                .put("NotificationText", field(null))
                .put("NotificationIcon", JSONObject().put("Visibility", "off")))
            .toString()
    }

    // =====================================================================
    // Modo desarrollo: script del TFT editable en vivo desde GitHub
    // =====================================================================

    // =====================================================================
    // Registro en línea: sube el registro al issue #3 cada ~60 s
    // =====================================================================

    @Volatile private var uploaderGen = 0

    private fun startUploader() {
        val gen = ++uploaderGen
        Thread {
            while (alive && gen == uploaderGen) {
                Thread.sleep(60_000)
                if (!prefs.getBoolean("uplog", false)) { uploadQueue.clear(); continue }
                if (prefs.getString("token", "").isNullOrBlank() || uploadQueue.isEmpty()) continue
                val lines = mutableListOf<String>()
                while (lines.size < 200) lines += (uploadQueue.poll() ?: break)
                try {
                    post3("```\n" + lines.joinToString("\n") + "\n```")
                } catch (e: Exception) {
                    lines.forEach { uploadQueue.add(it) } // reintento en el próximo ciclo
                }
            }
        }.start()
    }

    private fun post3(body: String) {
        http("POST", "/repos/$REPO/issues/3/comments", JSONObject().put("body", body).toString())
    }

    private fun startDevPoller() {
        if (!prefs.getBoolean("dev", false)) { devGen++; devPolling = false; devStatus = "apagado"; return }
        if (devPolling) return
        devPolling = true
        val gen = ++devGen
        devStatus = "buscando script…"
        Thread {
            while (alive && gen == devGen && prefs.getBoolean("dev", false)) {
                try {
                    val issue = JSONObject(http("GET", "/repos/$REPO/issues/2", null))
                    val stamp = issue.optString("updated_at")
                    if (stamp != devStamp) {
                        devStamp = stamp
                        val code = extractCode(issue.optString("body"))
                        tftExec.execute { loadScript(code, stamp) }
                    }
                } catch (e: Exception) {
                    devStatus = "sin conexión con GitHub (${e.message?.take(40)})"
                }
                Thread.sleep(15_000)
            }
            if (gen == devGen) { devPolling = false; devStatus = "apagado" }
        }.start()
    }

    /** Toma el código entre ```js … ``` si existe; si no, todo el texto. */
    private fun extractCode(body: String): String {
        val m = Regex("""```(?:js|javascript)?\s*\n([\s\S]*?)```""").find(body)
        return m?.groupValues?.get(1) ?: body
    }

    private fun loadScript(code: String, stamp: String) {
        val cx = org.mozilla.javascript.Context.enter()
        try {
            cx.optimizationLevel = -1 // obligatorio en Android
            val scope = cx.initSafeStandardObjects() // sin acceso a Java ni al sistema
            cx.evaluateString(scope, code, "tft.js", 1, null)
            val hasRender = scope.get("render", scope) is org.mozilla.javascript.Function
            if (!hasRender) throw IllegalStateException("el script no define render(nav, phone)")
            devScope = scope
            devStatus = "activo (script del ${stamp.replace('T', ' ').take(16)})"
            log("Script cargado ✓")
            // Redibujar al tiro con la última indicación
            lastNavKey = ""
            NavListener.last?.let { onNav(it) }
        } catch (e: Throwable) {
            devStatus = "error al cargar: ${e.message?.take(80)}"
            log("Script con error: ${e.message?.take(60)}")
        } finally {
            org.mozilla.javascript.Context.exit()
        }
    }

    private fun scriptNavJson(i: NavInfo): String {
        val navJson = JSONObject()
            .put("icon", i.icon).put("dist", i.distValue ?: JSONObject.NULL)
            .put("unit", i.distUnit ?: JSONObject.NULL).put("road", i.road ?: JSONObject.NULL)
            .put("eta", i.eta ?: JSONObject.NULL).put("remaining", i.remaining ?: JSONObject.NULL)
            .put("minutes", i.minutes ?: JSONObject.NULL).put("rerouting", i.rerouting)
            .put("raw", org.json.JSONArray(i.raw))
        val tm = getSystemService(TelephonyManager::class.java)
        val level = try { if (Build.VERSION.SDK_INT >= 28) tm.signalStrength?.level else null } catch (_: Exception) { null }
        val phoneJson = JSONObject()
            .put("battery", batteryText()?.removeSuffix("%")?.toIntOrNull() ?: JSONObject.NULL)
            .put("net", signalText() ?: JSONObject.NULL)
            .put("signal", level ?: JSONObject.NULL)
            .put("intercom", intercomLevel ?: JSONObject.NULL)
            .put("time", SimpleDateFormat("HH:mm", locale).format(Date()))
        val call = "(function(){var n=JSON.parse(" + JSONObject.quote(navJson.toString()) + ");" +
            "var p=JSON.parse(" + JSONObject.quote(phoneJson.toString()) + ");" +
            "if(typeof parse==='function'){var q=parse(n.raw,n);if(q)n=q;}" +
            "return JSON.stringify(render(n,p));})()"
        val cx = org.mozilla.javascript.Context.enter()
        val out: String
        try {
            cx.optimizationLevel = -1
            out = org.mozilla.javascript.Context.toString(cx.evaluateString(devScope, call, "llamada", 1, null))
        } finally {
            org.mozilla.javascript.Context.exit()
        }
        val r = JSONObject(out)
        fun text(k: String) = field(r.optString(k, "").takeIf { it.isNotBlank() && it != "null" })
        val ui = JSONObject()
            .put("TurnRoad", text("TurnRoad"))
            .put("TurnDist", text("TurnDist"))
            .put("TurnDistUnit", text("TurnDistUnit"))
            .put("TurnIcon", JSONObject().put("Image", r.optString("TurnIcon", i.icon))
                .put("Visibility", if (r.optString("TurnIcon", "x").isBlank()) "off" else "full"))
            .put("GpsIcon", JSONObject().put("Image", "GPS")
                .put("Visibility", if (!r.optBoolean("GpsIcon", true)) "off" else gpsVis()))
            .put("ETA", text("ETA"))
            .put("Dist2Target", text("Dist2Target"))
            .put("TurnInfo", text("TurnInfo"))
            .put("NotificationText", field(null))
            .put("NotificationIcon", JSONObject().put("Visibility", "off"))
        devStatus = "activo (script del ${devStamp.replace('T', ' ').take(16)})"
        return JSONObject().put("UiContext", "guidance").put("UpdateUI", ui).toString()
    }

    /**
     * "(31min)", "(1h05)" o "(ya)". Si Maps no manda los minutos (tu Maps solo
     * manda "Llegada: 14:03"), se calculan con la hora del celular.
     * Sin espacios internos para que el TFT no los corte.
     */
    private fun minutesText(i: NavInfo): String? {
        var left = i.minutes
        if (left == null && i.eta != null) {
            val p = i.eta.split(":").mapNotNull { it.toIntOrNull() }
            if (p.size == 2) {
                val c = java.util.Calendar.getInstance()
                left = (p[0] * 60 + p[1]) - (c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE))
                if (left < 0) left += 24 * 60
            }
        }
        return when {
            left == null -> null
            left == 0 -> "(ya)"
            left >= 60 -> "(${left / 60}h${"%02d".format(left % 60)})"
            else -> "(${left}min)"
        }
    }

    /** "36%" */
    // ---- Batería del intercomunicador (p. ej. EJEAS V6 Pro+), la misma que muestra Android en Bluetooth ----
    @Volatile private var intercomLevel: Int? = null
    @Volatile private var intercomName: String? = null
    private var headsetProxy: android.bluetooth.BluetoothProfile? = null

    private fun devName(d: android.bluetooth.BluetoothDevice?): String? =
        try { d?.name } catch (_: SecurityException) { null }

    private fun isIntercom(d: android.bluetooth.BluetoothDevice?): Boolean = Devices.isIntercom(this, d)

    /** API oculta de Android (la que usa Ajustes → Bluetooth); si no existe, null. */
    private fun readLevel(d: android.bluetooth.BluetoothDevice): Int? = try {
        (android.bluetooth.BluetoothDevice::class.java.getMethod("getBatteryLevel").invoke(d) as? Int)?.takeIf { it in 0..100 }
    } catch (_: Throwable) { null }

    private fun setIntercom(name: String?, level: Int?) {
        if (level == intercomLevel && name == intercomName) return
        intercomLevel = level; intercomName = name
        log(if (level != null) "INTERCOM $name: $level%" else "INTERCOM sin dato", upload = false)
    }

    private val intercomReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            val d: android.bluetooth.BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33)
                i.getParcelableExtra(android.bluetooth.BluetoothDevice.EXTRA_DEVICE, android.bluetooth.BluetoothDevice::class.java)
            else @Suppress("DEPRECATION") i.getParcelableExtra(android.bluetooth.BluetoothDevice.EXTRA_DEVICE)
            if (!isIntercom(d)) return
            when (i.action) {
                "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED" ->
                    // -1 = "no sé" (pasa al reconectar perfiles): se ignora en vez de borrar el dato
                    i.getIntExtra("android.bluetooth.device.extra.BATTERY_LEVEL", -1).takeIf { it in 0..100 }
                        ?.let { setIntercom(devName(d), it) }
                android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED ->
                    if (devName(d) == intercomName) setIntercom(null, null)
            }
        }
    }

    private fun startIntercom() {
        if (!btAllowed()) return
        val f = android.content.IntentFilter().apply {
            addAction("android.bluetooth.device.action.BATTERY_LEVEL_CHANGED")
            addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(intercomReceiver, f, RECEIVER_EXPORTED)
            else registerReceiver(intercomReceiver, f)
        } catch (_: Exception) { }
        try {
            btAdapter().getProfileProxy(this, object : android.bluetooth.BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: android.bluetooth.BluetoothProfile) {
                    headsetProxy = proxy; refreshIntercom()
                }
                override fun onServiceDisconnected(profile: Int) { headsetProxy = null }
            }, android.bluetooth.BluetoothProfile.HEADSET)
        } catch (_: Exception) { }
    }

    private fun refreshIntercom() {
        val devs = try { headsetProxy?.connectedDevices } catch (_: SecurityException) { null } ?: return
        val d = devs.firstOrNull { isIntercom(it) }
        if (d == null) { if (intercomName != null) setIntercom(null, null); return }
        readLevel(d)?.let { setIntercom(devName(d), it) }
    }

    private fun stopIntercom() {
        try { unregisterReceiver(intercomReceiver) } catch (_: Exception) { }
        try { headsetProxy?.let { btAdapter().closeProfileProxy(android.bluetooth.BluetoothProfile.HEADSET, it) } } catch (_: Exception) { }
        headsetProxy = null
    }

    /** Junto a la bandera: arriba el intercomunicador ("I 80%", si se conoce), abajo celular y red ("72% 4G"). */
    private fun intercomText(): String? = intercomLevel?.let { if (it >= 100) "I100%" else "I $it%" }
    private fun phoneText(): String? = listOfNotNull(batteryText(), signalText()).joinToString(" ").ifBlank { null }

    private fun batteryText(): String? = try {
        getSystemService(BatteryManager::class.java)
            .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            .takeIf { it in 0..100 }?.let { "$it%" }
    } catch (_: Exception) { null }

    /** "4G", "5G"… o "sin señal". */
    private fun signalText(): String? = try {
        val tm = getSystemService(TelephonyManager::class.java)
        val level = if (Build.VERSION.SDK_INT >= 28) tm.signalStrength?.level else null
        if (level == 0) "sin señal" else {
            val net = if (has(Manifest.permission.READ_PHONE_STATE)) when (tm.dataNetworkType) {
                TelephonyManager.NETWORK_TYPE_NR -> "5G"
                TelephonyManager.NETWORK_TYPE_LTE -> "4G"
                TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_HSPA,
                TelephonyManager.NETWORK_TYPE_HSDPA, TelephonyManager.NETWORK_TYPE_UMTS -> "3G"
                TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GPRS -> "2G"
                else -> null
            } else null
            net ?: "con señal"
        }
    } catch (_: Exception) { null }

    private fun closeKtm() {
        try { sock?.close() } catch (_: Exception) { }
        sock = null
    }

    private fun fetchComments(since: String): List<JSONObject> {
        val arr = JSONArray(http("GET", "/repos/$REPO/issues/$ISSUE/comments?per_page=100&since=$since", null))
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    private fun post(body: String) {
        http("POST", "/repos/$REPO/issues/$ISSUE/comments", JSONObject().put("body", body).toString())
    }

    private fun http(method: String, path: String, body: String?): String {
        val c = URL("https://api.github.com$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 15_000; c.readTimeout = 15_000
        c.setRequestProperty("Authorization", "Bearer ${prefs.getString("token", "")}")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        val text = (if (code < 300) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
        if (code >= 300) throw RuntimeException("GitHub $code: ${text.take(120)}")
        return text
    }

    private fun version() = packageManager.getPackageInfo(packageName, 0).versionName

    private fun hex(b: ByteArray) = b.joinToString(" ") { "%02X".format(it) }
    private fun ascii(b: ByteArray) = String(b.map { if (it in 32..126) it.toInt().toChar() else '.' }.toCharArray())

    // =====================================================================
    // Notificación, primer plano y silencio
    // =====================================================================

    private fun buildNotification(title: String, text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RideService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_nav)
            .setColor(0xFFFF6600.toInt())
            .setContentTitle(title)
            .setContentText(if (bridgeOn) "$text · puente activo" else text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(
                Icon.createWithResource(this, android.R.drawable.ic_media_pause), "Detener", stop
            ).build())
            .apply { if (pagesOn()) setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken)) }
            .build()
    }

    private fun startForegroundCompat(n: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            if (Build.VERSION.SDK_INT >= 31 && has(Manifest.permission.BLUETOOTH_CONNECT))
                types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            val withLoc = if (has(Manifest.permission.ACCESS_FINE_LOCATION)) types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else types
            try {
                startForeground(NOTIF_ID, n, withLoc)
            } catch (e: Exception) {
                // Iniciado solo y sin "ubicación todo el tiempo": arranca sin GPS
                startForeground(NOTIF_ID, n, types)
                log("⚠ Sin GPS en inicio automático: falta 'Permitir todo el tiempo' en Ubicación")
            }
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private var focusRequest: AudioFocusRequest? = null

    private fun stopSilence() {
        playing = false
        silenceThread?.join(500)
        silenceThread = null
        try { track?.run { stop(); release() } } catch (_: Exception) { }
        track = null
        focusRequest?.let { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
        focusRequest = null
    }

    private fun startSilence() {
        if (playing) return
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attrs).build()
        focusRequest = req
        getSystemService(AudioManager::class.java).requestAudioFocus(req)
        val rate = 44100
        val bufBytes = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(
                AudioFormat.Builder().setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            )
            .setBufferSizeInBytes(bufBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = t
        playing = true
        t.play()
        silenceThread = Thread {
            val zeros = ShortArray(bufBytes / 2)
            while (playing) t.write(zeros, 0, zeros.size)
        }.also { it.start() }
    }

    override fun onDestroy() {
        running = false
        alive = false
        bridgeOn = false
        bridgeGen++
        devGen++
        devStatus = "apagado"
        currentText = ""
        NavListener.onUpdate = null
        tftExec.shutdownNow()
        releaseTft() // no dejar el tablero pegado en navegación
        TripStore.stop()
        stopIntercom()
        closeKtm()
        handler.removeCallbacksAndMessages(null)
        getSystemService(LocationManager::class.java).removeUpdates(this)
        save()
        stopSilence()
        session.release()
        log("Servicio detenido")
        super.onDestroy()
    }
}
