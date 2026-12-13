package com.example.holaktm

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/**
 * Pantalla única de NavBie (negro y naranjo).
 *
 * A la vista queda solo lo de todos los días:
 *  1. Estado + Iniciar / Detener (y los permisos que falten)
 *  2. Navegación: qué está entendiendo de Google Maps / Waze
 *  3. Último viaje (si las estadísticas están activadas)
 *
 * Todo lo demás vive plegado en "Opciones de desarrollo":
 * ajustes de pantalla, conexión con Claude y registro.
 */
@SuppressLint("UseSwitchCompatOrMaterialCode", "BatteryLife", "SetTextI18n")
class MainActivity : Activity() {

    private companion object { const val REQ_EXPORT = 7 }

    private val black = Color.BLACK
    private val cardColor = Color.rgb(24, 24, 24)
    private val orange = Color.rgb(255, 102, 0)
    private val white = Color.rgb(240, 240, 240)
    private val grey = Color.rgb(160, 160, 160)
    private val green = Color.rgb(76, 175, 80)

    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences(RideService.PREFS, MODE_PRIVATE) }

    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var startStop: Button
    private lateinit var permsBox: LinearLayout
    private lateinit var navStatus: TextView
    private lateinit var tripCard: View
    private lateinit var lastTrip: TextView
    private lateinit var devBox: LinearLayout
    private lateinit var devStatus: TextView
    private lateinit var mapsRaw: TextView
    private lateinit var logView: TextView
    private lateinit var tripsBox: LinearLayout
    private lateinit var bikeBtn: Button
    private lateinit var modelBtn: Button
    private lateinit var idleBtn: Button
    private lateinit var intercomBtn: Button
    private lateinit var tripsList: LinearLayout
    private var pendingExport: List<java.io.File> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        run { window.statusBarColor = black; window.navigationBarColor = black }
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        TripStore.init(filesDir)

        // ---------- 1. Estado ----------
        statusTitle = text(22f, white, bold = true)
        statusDetail = text(14f, grey).apply { setPadding(0, dp(2), 0, dp(12)) }
        startStop = Button(this).apply {
            textSize = 18f; isAllCaps = true; stateListAnimator = null
            setTypeface(typeface, Typeface.BOLD)
            minHeight = dp(56)
            setOnClickListener {
                if (RideService.running) startService(serviceIntent(RideService.ACTION_STOP))
                else startForegroundService(Intent(this@MainActivity, RideService::class.java))
            }
        }
        permsBox = column()
        val autoSwitch = switch("Inicio automático (al conectar la moto o al empezar a navegar)", "autostart", false) {
            permsBox.tag = null; refresh()
        }

        // ---------- 2. Navegación ----------
        navStatus = text(15f, white)

        // ---------- 3. Último viaje ----------
        lastTrip = text(15f, white)
        val lastTripBox = column(lastTrip).apply { visibility = View.GONE }
        tripCard = card(foldTitle("Último viaje", lastTripBox), lastTripBox)

        // ---------- Ajustes (plegado) ----------
        modelBtn = secondaryButton("") { chooseModel() }
        idleBtn = secondaryButton("") { chooseIdle() }
        bikeBtn = secondaryButton("") { chooseDevice(moto = true) }
        intercomBtn = secondaryButton("") { chooseDevice(moto = false) }
        val settingsBox = column(
            autoSwitch,
            switch("Batería y señal junto a la bandera", "corner", true),
            switch("Aviso \"GPS perdido\" en el TFT", "gpslost", true) { applyToService() },
            idleBtn,
            subtitle("Moto"),
            modelBtn,
            subtitle("Equipos Bluetooth"),
            bikeBtn, intercomBtn,
        ).apply { visibility = View.GONE }
        val settingsCard = card(foldTitle("Ajustes", settingsBox), settingsBox)
        paintDevices()

        // ---------- 3b. Viajes guardados (para exportar) ----------
        tripsList = column()
        tripsBox = column(
            text(13f, grey).apply { text = "Cada viaje queda guardado en el celular con todo lo que pasó. Elige cuáles exportar en un .zip para mandárselos a Claude." },
            tripsList,
            secondaryButton("Seleccionar todos") { tripChecks().forEach { it.isChecked = true } },
            secondaryButton("Exportar seleccionados (.zip)") { exportTrips() },
            secondaryButton("Borrar seleccionados") { deleteTrips() },
        ).apply { visibility = View.GONE }
        val tripsToggle = foldTitle("Viajes guardados", tripsBox) { if (it) rebuildTrips() }

        // ---------- 4. Opciones de desarrollo (plegado) ----------
        devStatus = text(13f, grey)
        val tokenField = EditText(this).apply {
            hint = "Token de GitHub"; setHintTextColor(grey); setTextColor(white)
            backgroundTintList = ColorStateList.valueOf(orange)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            visibility = if (hasToken()) View.GONE else View.VISIBLE
        }
        val tokenBtn = secondaryButton(if (hasToken()) "Cambiar token" else "Guardar token") {}
        tokenBtn.setOnClickListener {
            if (tokenField.visibility == View.GONE) {
                tokenField.visibility = View.VISIBLE; tokenBtn.text = "Guardar token"
            } else {
                val t = tokenField.text.toString().trim()
                if (t.isNotEmpty()) {
                    prefs.edit().putString("token", t).apply()
                    tokenField.setText(""); tokenField.visibility = View.GONE
                    tokenBtn.text = "Cambiar token"
                    RideService.log("Token guardado")
                }
            }
        }
        mapsRaw = text(12f, grey)
        logView = text(11f, grey).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true) }

        // v1.14: opciones fijas (ya no se tocan) — estadísticas y navegación siempre activas,
        // sin páginas en Audio y sin registro en línea (lo reemplaza "Viajes guardados")
        prefs.edit().putBoolean("stats", true).putBoolean("tftnav", true)
            .putBoolean("pages", false).putBoolean("uplog", false).apply()

        // Un solo interruptor para todo lo de desarrollo: puente + envíos + script en vivo
        val devMode = prefs.getBoolean("bridge", false) && prefs.getBoolean("writes", false)
        prefs.edit().putBoolean("devmode", devMode).apply()
        devBox = column(
            text(13f, grey).apply { text = "Respaldo para arreglar cosas en vivo con Claude (puente, envíos a la moto y script del TFT). Usar solo con la moto detenida." },
            devStatus, tokenField, tokenBtn,
            switch("Modo desarrollo con Claude", "devmode", false) { on ->
                prefs.edit().putBoolean("bridge", on).putBoolean("writes", on).putBoolean("dev", on).apply()
                RideService.log(if (on) "Modo desarrollo ACTIVADO" else "Modo desarrollo apagado")
                applyToService()
            },
            subtitle("Registro"),
            mapsRaw, logView,
        ).apply { visibility = View.GONE }
        val devToggle = foldTitle("Desarrollo", devBox)

        // ---------- Armado ----------
        val header = column(
            text(26f, orange, bold = true).apply { text = "NAVBIE" },
            text(13f, grey).apply { text = "${BikeModels.current(this@MainActivity).short} · v$version" },
        ).apply { setPadding(dp(20), dp(12), dp(20), dp(12)) }

        val content = column(
            card(statusTitle, statusDetail, startStop, permsBox),
            card(title("Navegación"), navStatus),
            settingsCard,
            tripCard,
            card(tripsToggle, tripsBox),
            card(devToggle, devBox),
        ).apply { setPadding(dp(16), dp(4), dp(16), dp(32)) }

        val root = column(header, ScrollView(this).apply { addView(content) }).apply {
            setBackgroundColor(black)
            // Android 15+ dibuja bajo la barra de estado: se deja el espacio justo
            setOnApplyWindowInsetsListener { v, insets ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val b = insets.getInsets(WindowInsets.Type.systemBars())
                    v.setPadding(0, b.top, 0, b.bottom)
                } else {
                    @Suppress("DEPRECATION")
                    v.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
                }
                insets
            }
        }
        setContentView(root)

        askPermissions()
    }

    // ---------------------------------------------------------------------
    // Actualización periódica
    // ---------------------------------------------------------------------

    override fun onResume() {
        super.onResume()
        handler.post(object : Runnable {
            override fun run() { refresh(); handler.postDelayed(this, 1000) }
        })
    }

    override fun onPause() {
        handler.removeCallbacksAndMessages(null)
        super.onPause()
    }

    private fun refresh() {
        val on = RideService.running
        val nav = NavListener.last
        val navOnTft = prefs.getBoolean("tftnav", true)

        statusTitle.text = if (on) "● Activo" else "○ Detenido"
        statusTitle.setTextColor(if (on) green else grey)
        statusDetail.text = when {
            !on -> "Toca Iniciar antes de salir"
            nav != null && navOnTft -> "Enviando la navegación al tablero"
            else -> "Listo: inicia tu ruta en Google Maps"
        } + if (RideService.bridgeOn) "\nPuente con Claude activo" else ""
        startStop.text = if (on) "Detener" else "Iniciar"
        startStop.background = if (on) outline() else filled(orange)
        startStop.setTextColor(if (on) orange else black)

        refreshPermissions()

        navStatus.text = when {
            !NavListener.hasAccess(this) -> "Falta el acceso a notificaciones"
            nav == null -> "Esperando una ruta de Google Maps o Waze"
            else -> iconName(nav.icon).replaceFirstChar { it.uppercase() } +
                (nav.distValue?.let { " en $it ${nav.distUnit ?: ""}" } ?: "") +
                (nav.road?.let { "\n$it" } ?: "") +
                (nav.eta?.let { "\nLlegada $it" } ?: "")
        }
        navStatus.setTextColor(if (nav == null) grey else white)

        tripCard.visibility = if (prefs.getBoolean("stats", true)) View.VISIBLE else View.GONE
        lastTrip.text = prefs.getString("lastTrip", null)?.replace(" · ", "\n")
            ?: "Aún no hay viajes con navegación"

        if (devBox.visibility == View.VISIBLE) {
            devStatus.text = "Script: ${RideService.devStatusText} · Token: ${if (hasToken()) "guardado" else "falta"}"
            mapsRaw.text = "Texto de Maps: ${NavListener.lastRaw.take(200).ifBlank { "—" }}"
            logView.text = RideService.logText()
        }
    }

    /** Muestra solo los permisos que faltan, cada uno con su botón. */
    private fun refreshPermissions() {
        val missing = mutableListOf<Pair<String, () -> Unit>>()
        if (!NavListener.hasAccess(this)) missing += "Acceso a notificaciones (para leer Google Maps)" to {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        if (Build.VERSION.SDK_INT >= 31 && !has(Manifest.permission.BLUETOOTH_CONNECT))
            missing += "Dispositivos cercanos (Bluetooth)" to { askPermissions() }
        if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) missing += "Ubicación (estadísticas)" to { askPermissions() }
        else if (prefs.getBoolean("autostart", false) && Build.VERSION.SDK_INT >= 29 &&
            !has(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
            missing += "Ubicación: \"Permitir todo el tiempo\" (para el inicio automático)" to {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:$packageName")))
            }
        if (!getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName))
            missing += "Batería sin restricciones" to {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                    .setData(Uri.parse("package:$packageName")))
            }
        val key = missing.joinToString { it.first }
        if (permsBox.tag == key) return
        permsBox.tag = key
        permsBox.removeAllViews()
        if (missing.isEmpty()) return
        permsBox.addView(text(14f, orange).apply { text = "Falta configurar:"; setPadding(0, dp(12), 0, dp(4)) })
        missing.forEach { (label, action) -> permsBox.addView(secondaryButton("→ $label") { action() }) }
    }

    // ---------------------------------------------------------------------
    // Equipos Bluetooth (moto e intercomunicador)
    // ---------------------------------------------------------------------

    private fun bonded(): List<android.bluetooth.BluetoothDevice> = try {
        getSystemService(android.bluetooth.BluetoothManager::class.java).adapter.bondedDevices
            .sortedBy { Devices.name(it) ?: "" }
    } catch (_: SecurityException) { emptyList() }

    private fun nameOf(addr: String) = bonded().firstOrNull { it.address == addr }?.let { Devices.name(it) } ?: addr

    private fun chooseModel() {
        val models = BikeModels.ALL
        val cur = models.indexOf(BikeModels.current(this)).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Modelo de moto")
            .setSingleChoiceItems(models.map { it.label }.toTypedArray(), cur) { d, which ->
                prefs.edit().putString("bikeModel", models[which].id).apply()
                paintDevices(); d.dismiss()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private val IDLE = listOf(0, 5, 10, 15, 30, 60)
    private fun idleLabel(m: Int) = if (m == 0) "nunca" else "$m min sin navegar"

    private fun chooseIdle() {
        val cur = IDLE.indexOf(prefs.getInt("idleMin", 15)).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Apagar la app sola")
            .setSingleChoiceItems(IDLE.map { idleLabel(it) }.toTypedArray(), cur) { d, which ->
                prefs.edit().putInt("idleMin", IDLE[which]).apply()
                paintDevices(); d.dismiss()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun paintDevices() {
        idleBtn.text = "Apagado automático: " + idleLabel(prefs.getInt("idleMin", 15))
        modelBtn.text = "Modelo: " + BikeModels.current(this).label
        val b = Devices.bikeChoice(this)
        bikeBtn.text = "Moto: " + if (b == Devices.AUTO) "automática (nombre con KTM)" else nameOf(b)
        intercomBtn.text = "Intercomunicador: " + when (val i = Devices.intercomChoice(this)) {
            Devices.AUTO -> "automático (cualquier audífono)"
            Devices.NONE -> "ninguno"
            else -> nameOf(i)
        }
    }

    private fun chooseDevice(moto: Boolean) {
        if (Build.VERSION.SDK_INT >= 31 && !has(Manifest.permission.BLUETOOTH_CONNECT)) { askPermissions(); return }
        val devs = bonded()
        val labels = mutableListOf(if (moto) "Automática (nombre con KTM)" else "Automático (cualquier audífono)")
        val values = mutableListOf(Devices.AUTO)
        if (!moto) { labels += "Ninguno"; values += Devices.NONE }
        devs.forEach { labels += (Devices.name(it) ?: it.address); values += it.address }
        val key = if (moto) "bikeAddr" else "intercomAddr"
        val current = values.indexOf(prefs.getString(key, Devices.AUTO)).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(if (moto) "¿Cuál es tu moto?" else "¿Cuál es tu intercomunicador?")
            .setSingleChoiceItems(labels.toTypedArray(), current) { d, which ->
                prefs.edit().putString(key, values[which]).apply()
                RideService.log("${if (moto) "Moto" else "Intercomunicador"} elegido: ${labels[which]}", upload = false)
                paintDevices(); d.dismiss()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---------------------------------------------------------------------
    // Viajes guardados
    // ---------------------------------------------------------------------

    private fun tripChecks(): List<CheckBox> =
        (0 until tripsList.childCount).mapNotNull { tripsList.getChildAt(it) as? CheckBox }

    private fun rebuildTrips() {
        tripsList.removeAllViews()
        val files = TripStore.list()
        if (files.isEmpty()) {
            tripsList.addView(text(14f, grey).apply { text = "Aún no hay viajes guardados"; setPadding(0, dp(8), 0, dp(4)) })
            return
        }
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        files.forEach { f ->
            tripsList.addView(CheckBox(this).apply {
                text = TripStore.label(f); textSize = 14f; setTextColor(white); tag = f
                buttonTintList = ColorStateList(states, intArrayOf(orange, grey))
                setPadding(dp(4), dp(6), 0, dp(6))
            })
        }
    }

    private fun selectedTrips(): List<java.io.File> = tripChecks().filter { it.isChecked }.mapNotNull { it.tag as? java.io.File }

    private fun exportTrips() {
        val sel = selectedTrips()
        if (sel.isEmpty()) { toast("Marca al menos un viaje"); return }
        pendingExport = sel
        val name = "navbie_viajes_" + java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm", java.util.Locale.US).format(java.util.Date()) + ".zip"
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip")
            .putExtra(Intent.EXTRA_TITLE, name), REQ_EXPORT)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_EXPORT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val files = pendingExport
        Thread {
            val msg = try {
                val n = contentResolver.openOutputStream(uri)!!.use { TripStore.exportZip(files, it) }
                "Exportados $n viajes"
            } catch (e: Exception) { "No se pudo exportar: ${e.message}" }
            runOnUiThread { toast(msg); RideService.log(msg, upload = false) }
        }.start()
    }

    private fun deleteTrips() {
        val sel = selectedTrips()
        if (sel.isEmpty()) { toast("Marca al menos un viaje"); return }
        AlertDialog.Builder(this)
            .setTitle("Borrar ${sel.size} viaje(s)")
            .setMessage("Se borran del celular y no se pueden recuperar. Si los quieres guardar, expórtalos primero.")
            .setPositiveButton("Borrar") { _, _ -> toast("Borrados ${TripStore.delete(sel)}"); rebuildTrips() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun toast(t: String) = android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_SHORT).show()

    // ---------------------------------------------------------------------
    // Utilidades
    // ---------------------------------------------------------------------

    private fun iconName(icon: String) = when {
        icon == "GO_STRAIGHT" -> "seguir recto"
        icon == "START" -> "inicio de ruta"
        icon == "END" -> "llegada"
        icon == "UNDEFINED" -> "recalculando"
        icon.startsWith("RAB_SECT") -> "rotonda"
        icon.contains("UTURN") -> "vuelta en U"
        icon.contains("LEFT") -> "a la izquierda"
        icon.contains("RIGHT") -> "a la derecha"
        else -> icon
    }

    private fun askPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.READ_PHONE_STATE,
        )
        if (Build.VERSION.SDK_INT >= 31) {
            perms += Manifest.permission.BLUETOOTH_CONNECT
            perms += Manifest.permission.BLUETOOTH_SCAN
        }
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        val missing = perms.filter { !has(it) }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun hasToken() = prefs.getString("token", "").orEmpty().isNotBlank()

    private fun serviceIntent(action: String) = Intent(this, RideService::class.java).setAction(action)

    /** Avisa al servicio que cambió un ajuste (y lo enciende si se activó el puente). */
    private fun applyToService() {
        if (RideService.running) startService(serviceIntent(RideService.ACTION_APPLY))
        else if (prefs.getBoolean("bridge", false)) startForegroundService(serviceIntent(RideService.ACTION_APPLY))
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    private fun filled(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(12).toFloat() }
    private fun outline() = GradientDrawable().apply {
        setColor(cardColor); cornerRadius = dp(12).toFloat(); setStroke(dp(2), orange)
    }

    private fun text(size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun title(t: String) = text(18f, orange, bold = true).apply { text = t; setPadding(0, 0, 0, dp(6)) }

    private fun subtitle(t: String) = text(13f, orange, bold = true).apply {
        text = t.uppercase(); setPadding(0, dp(18), 0, dp(4))
    }

    private fun column(vararg views: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        views.forEach { addView(it) }
    }

    private fun card(vararg views: View) = column(*views).apply {
        background = filled(cardColor).apply { cornerRadius = dp(16).toFloat() }
        setPadding(dp(16), dp(14), dp(16), dp(14))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) }
    }

    private fun secondaryButton(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; stateListAnimator = null
        setTextColor(orange); background = filled(Color.rgb(44, 44, 44))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(6) }
        setOnClickListener { onClick() }
    }

    /** Título que pliega / despliega una sección. */
    private fun foldTitle(label: String, target: View, onToggle: ((Boolean) -> Unit)? = null) = text(18f, orange, bold = true).apply {
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(40)
        fun paint() { text = (if (target.visibility == View.VISIBLE) "▾  " else "▸  ") + label }
        paint()
        setOnClickListener {
            target.visibility = if (target.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            paint(); onToggle?.invoke(target.visibility == View.VISIBLE); refresh()
        }
    }

    private fun switch(label: String, key: String, def: Boolean, onChange: ((Boolean) -> Unit)? = null) =
        Switch(this).apply {
            text = label; textSize = 15f; setTextColor(white)
            setPadding(0, dp(8), 0, dp(8))
            val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
            thumbTintList = ColorStateList(states, intArrayOf(orange, Color.rgb(150, 150, 150)))
            trackTintList = ColorStateList(states, intArrayOf(Color.argb(150, 255, 102, 0), Color.rgb(70, 70, 70)))
            isChecked = prefs.getBoolean(key, def)
            setOnCheckedChangeListener { _, on ->
                prefs.edit().putBoolean(key, on).apply()
                onChange?.invoke(on)
            }
        }
}
