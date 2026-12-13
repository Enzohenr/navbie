package com.example.holaktm

import android.bluetooth.BluetoothDevice
import android.content.Context

/**
 * Qué equipo Bluetooth es la moto y cuál el intercomunicador. Se eligen en la app
 * (Ajustes); si no se ha elegido, la moto es la que tiene "KTM" en el nombre y el
 * intercomunicador es cualquier audífono conectado que no sea la moto.
 */
object Devices {
    const val AUTO = "auto"
    const val NONE = "none"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(RideService.PREFS, Context.MODE_PRIVATE)

    fun name(d: BluetoothDevice?): String? = try { d?.name } catch (_: SecurityException) { null }

    fun bikeChoice(ctx: Context): String = prefs(ctx).getString("bikeAddr", AUTO) ?: AUTO
    fun intercomChoice(ctx: Context): String = prefs(ctx).getString("intercomAddr", AUTO) ?: AUTO

    fun isBike(ctx: Context, d: BluetoothDevice?): Boolean {
        d ?: return false
        val c = bikeChoice(ctx)
        return if (c == AUTO) name(d)?.contains(BikeModels.current(ctx).nameHint, ignoreCase = true) == true else d.address == c
    }

    fun isIntercom(ctx: Context, d: BluetoothDevice?): Boolean {
        d ?: return false
        return when (val c = intercomChoice(ctx)) {
            NONE -> false
            AUTO -> name(d) != null && !isBike(ctx, d)
            else -> d.address == c
        }
    }
}
