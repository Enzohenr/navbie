package com.example.holaktm

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.provider.Settings

/**
 * Lee la notificación de navegación de Google Maps / Waze y la pasa
 * al servicio principal. El usuario tiene que darle acceso a notificaciones.
 */
class NavListener : NotificationListenerService() {

    companion object {
        /** Última vez que Maps cambió algo (metros, maniobra…). Sirve para saber si sigue estimando sin GPS. */
        @Volatile var lastChangeMs = 0L
        val NAV_APPS = setOf("com.google.android.apps.maps", "com.waze")
        @Volatile var last: NavInfo? = null
        @Volatile var lastRaw = ""
        @Volatile private var lastLoggedKey = ""
        @Volatile var onUpdate: ((NavInfo?) -> Unit)? = null

        fun hasAccess(ctx: Context): Boolean {
            val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
            return flat.contains(ComponentName(ctx, NavListener::class.java).flattenToString())
        }
    }

    override fun onListenerConnected() {
        try {
            activeNotifications?.filter { it.packageName in NAV_APPS }?.forEach { handle(it) }
        } catch (_: Exception) { }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName in NAV_APPS) handle(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName !in NAV_APPS) return
        // ¿Queda alguna otra notificación de navegación activa?
        val still = try { activeNotifications?.any { it.packageName in NAV_APPS && it.isOngoing } } catch (_: Exception) { false }
        if (still != true) {
            last = null
            RideService.log("Navegación terminada")
            onUpdate?.invoke(null)
        }
    }

    private fun handle(sbn: StatusBarNotification) {
        if (!sbn.isOngoing) return
        val e = sbn.notification.extras
        val fields = listOf(
            e.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            e.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            e.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            e.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            e.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString(),
        ) + (e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.map { it.toString() } ?: emptyList())
        val raw = fields.filterNotNull().joinToString(" | ")
        // Maps a veces manda la notificación vacía un instante: se ignora y queda la pantalla anterior
        if (fields.filterNotNull().all { it.isBlank() }) return
        if (raw == lastRaw) return
        lastRaw = raw
        lastChangeMs = System.currentTimeMillis()
        val rawList = fields.filterNotNull()
        val dev = getSharedPreferences(RideService.PREFS, MODE_PRIVATE).getBoolean("dev", false)
        val parsed = NavParser.parse(fields)
        if (parsed == null) RideService.problem("Maps sin entender: «${raw.take(80)}»")
        val info = parsed?.copy(raw = rawList)
            ?: if (dev) NavInfo("UNDEFINED", null, null, null, null, null, raw = rawList) else null
        if (info == null) return
        if (!RideService.running) AutoStart.start(this, "navegación de Maps")
        last = info
        // Al registro en línea solo va la primera vez de cada maniobra
        val key = "${info.icon}|${info.road}"
        RideService.log(
            "MAPS «$raw» → ${info.icon} ${info.distValue ?: ""}${info.distUnit ?: ""} | ${info.road ?: ""} | ${info.eta ?: ""}",
            upload = key != lastLoggedKey
        )
        lastLoggedKey = key
        onUpdate?.invoke(info)
    }
}
