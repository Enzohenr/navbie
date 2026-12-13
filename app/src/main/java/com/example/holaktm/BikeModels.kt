package com.example.holaktm

import android.content.Context
import java.util.UUID

/**
 * Modelos de moto que NavBie sabe manejar. Cada uno guarda lo que hace funcionar
 * su tablero. Para sumar otra moto: agregar un BikeModel probado en esa moto.
 */
data class BikeModel(
    val id: String,
    val label: String,       // lo que ve el usuario en la lista
    val short: String,       // cabecera de la app
    val channel: UUID,       // canal Bluetooth (RFCOMM) del tablero
    val nameHint: String,    // texto del nombre Bluetooth para reconocerla sola
)

object BikeModels {
    val ALL = listOf(
        BikeModel(
            id = "ktm390adv_gen2",
            label = "KTM 390 Adventure (2020-2023, TFT con KTM MY RIDE)",
            short = "KTM 390 Adventure",
            channel = UUID.fromString("cc4c1fb3-482e-4389-bdeb-57b7aac889ae"),
            nameHint = "KTM",
        ),
    )

    fun current(ctx: Context): BikeModel {
        val id = ctx.getSharedPreferences(RideService.PREFS, Context.MODE_PRIVATE).getString("bikeModel", null)
        return ALL.firstOrNull { it.id == id } ?: ALL.first()
    }
}
