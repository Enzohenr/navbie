package com.example.holaktm

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * Inicio automático (opcional, ajuste "autostart"):
 *  - cuando el celular se conecta por Bluetooth a la moto elegida en Ajustes, o
 *  - cuando Google Maps / Waze empieza a navegar (lo llama NavListener).
 */
object AutoStart {

    fun enabled(ctx: Context) =
        ctx.getSharedPreferences(RideService.PREFS, Context.MODE_PRIVATE).getBoolean("autostart", false)

    fun start(ctx: Context, why: String) {
        if (RideService.running || !enabled(ctx)) return
        try {
            ctx.startForegroundService(Intent(ctx, RideService::class.java).putExtra(RideService.EXTRA_AUTO, why))
        } catch (e: Exception) {
            RideService.log("⚠ No pude iniciar solo ($why): ${e.javaClass.simpleName}")
        }
    }
}

/** Escucha la conexión Bluetooth con la moto (la elegida en Ajustes). */
class BikeConnectReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        if (Build.VERSION.SDK_INT >= 31 &&
            ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
        val dev: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        if (Devices.isBike(ctx, dev)) AutoStart.start(ctx, "moto conectada (${Devices.name(dev)})")
    }
}
