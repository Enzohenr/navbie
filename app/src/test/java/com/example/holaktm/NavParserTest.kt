package com.example.holaktm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NavParserTest {

    @Test fun giroDerechaConCalle() {
        val i = NavParser.parse(listOf("350 m", "Gira a la derecha hacia Av. Providencia", "13 min · 5,9 km · Llegada: 13:05"))!!
        assertEquals("QUITE_RIGHT", i.icon)
        assertEquals("350", i.distValue)
        assertEquals("m", i.distUnit)
        assertEquals("Av. Providencia", i.road)
        assertEquals("13:05", i.eta)
        assertEquals("5,9 km", i.remaining)
    }

    @Test fun espaciosEspecialesDeMaps() {
        val i = NavParser.parse(listOf("1,2 km", "Mantente a la izquierda hacia Ruta 68", "25 min · 18 km · 13:40"))!!
        assertEquals("KEEP_LEFT", i.icon)
        assertEquals("1,2", i.distValue)
        assertEquals("km", i.distUnit)
        assertEquals("Ruta 68", i.road)
        assertEquals("13:40", i.eta)
    }

    @Test fun rotondaSegundaSalida() {
        val i = NavParser.parse(listOf("200 m", "En la rotonda, toma la segunda salida hacia Los Leones"))!!
        assertEquals("RAB_SECT_8_RH", i.icon)
        assertEquals("Los Leones", i.road)
    }

    @Test fun rotondaConNumero() {
        assertEquals("RAB_SECT_12_RH", NavParser.maneuverOf("En la rotonda, toma la 3.ª salida"))
    }

    @Test fun levementeYBruscamente() {
        assertEquals("LIGHT_LEFT", NavParser.maneuverOf("Gira levemente a la izquierda"))
        assertEquals("HEAVY_RIGHT", NavParser.maneuverOf("Gira bruscamente a la derecha"))
    }

    @Test fun continuaRecto() {
        val i = NavParser.parse(listOf("2 km", "Continúa por Costanera Norte durante 2 km"))!!
        assertEquals("GO_STRAIGHT", i.icon)
        assertEquals("Costanera Norte", i.road)
    }

    @Test fun salidaAutopistaYCambioSentido() {
        assertEquals("LEAVE_HIGHWAY_RIGHT_LANE", NavParser.maneuverOf("Toma la salida 12 hacia Ruta 5 Sur"))
        assertEquals("UTURN_LEFT", NavParser.maneuverOf("Haz un cambio de sentido a la izquierda"))
    }

    @Test fun llegada() {
        assertEquals("END", NavParser.maneuverOf("Has llegado a tu destino"))
    }

    @Test fun ingles() {
        val i = NavParser.parse(listOf("300 m", "Turn left onto Main St", "10 min · 3.4 km · 14:20 ETA"))!!
        assertEquals("QUITE_LEFT", i.icon)
        assertEquals("Main St", i.road)
        assertEquals("14:20", i.eta)
    }

    @Test fun sinManiobra() {
        assertNull(NavParser.parse(listOf("Google Maps", "Buscando GPS")))
    }

    @Test fun dirigeteAlInicio() {
        val i = NavParser.parse(listOf("Dirígete al norte por Los Aromos", "31 min · 13:39"))!!
        assertEquals("GO_STRAIGHT", i.icon)
        assertEquals("Los Aromos", i.road)
        assertEquals("13:39", i.eta)
    }

    @Test fun minutosRestantes() {
        assertEquals(34, NavParser.minutesOf("34 min · 13:49"))
        assertEquals(65, NavParser.minutesOf("1 h 5 min · 14:20"))
        assertEquals(120, NavParser.minutesOf("2 h · 15:00"))
    }

    @Test fun iniciandoYLlegando() {
        assertEquals("START", NavParser.parse(listOf("Iniciando navegación…"))!!.icon)
        val l = NavParser.parse(listOf("Llegando", "a Plaza Central"))!!
        assertEquals("END", l.icon)
        assertEquals("Plaza Central", l.road)
        assertEquals("Casa", NavParser.parse(listOf("Llegando", "a Casa"))!!.road)
    }

    @Test fun recalculando() {
        val r = NavParser.parse(listOf("Volviendo a calcular la ruta…"))!!
        assertEquals(true, r.rerouting)
    }

    @Test fun abreviarCalles() {
        assertEquals("Av. Lib. Los Robles", NavParser.shortRoad("Avenida Libertador Los Robles Oriente"))
        assertEquals("Gral. Prat", NavParser.shortRoad("General Prat"))
        assertEquals("Los Aromos", NavParser.shortRoad("Los Aromos"))
        assertEquals("Sta. Elisa", NavParser.shortRoad("Santa Elisa"))
    }

    // ---- v1.12: textos reales de la ruta del 15-11-2026 ----

    @Test fun redirigiendoEsRecalculando() {
        val i = NavParser.parse(listOf("Redirigiendo...", "Llegada: "))!!
        assertEquals(true, i.rerouting)
    }

    @Test fun rampaPorCarrilIzquierdo() {
        val i = NavParser.parse(listOf("Utiliza el carril izquierdo para tomar la rampa en dirección Al Sur", "Llegada: 14:05"))!!
        assertEquals("LEAVE_HIGHWAY_LEFT_LANE", i.icon)
    }

    @Test fun rampaPorCarrilDerecho() {
        val i = NavParser.parse(listOf("750 m · Utiliza el carril derecho para tomar la rampa en dirección Al Oriente", "Llegada: 14:05"))!!
        assertEquals("LEAVE_HIGHWAY_RIGHT_LANE", i.icon)
        assertEquals("750", i.distValue)
    }

    @Test fun salDelAparcamiento() {
        val i = NavParser.parse(listOf("Sal del aparcamiento en dirección a Av. Los Olmos", "Llegada: 14:05"))!!
        assertEquals("GO_STRAIGHT", i.icon)
        assertEquals("Av. Los Olmos", i.road)
    }

    @Test fun cuadraFinalEsLlegando() {
        val i = NavParser.parse(listOf("160 m · Dr. Ejemplo 100", "Llegada: 14:04"))!!
        assertEquals("END", i.icon)
        assertEquals("160", i.distValue)
        assertEquals("m", i.distUnit)
        assertEquals("Dr. Ejemplo 100", i.road)
        assertEquals("14:04", i.eta)
    }

    @Test fun llegandoSinDistancia() {
        val i = NavParser.parse(listOf("Llegando", "a Dr. Ejemplo 100"))!!
        assertEquals("END", i.icon)
        assertNull(i.distValue)
    }

    @Test fun incorporateAutopistaSinRutaExtra() {
        val i = NavParser.parse(listOf("180 m · Incorpórate a Autop. Central/Ruta 5", "Llegada: 14:05"))!!
        assertEquals("ENTER_HIGHWAY_RIGHT_LANE", i.icon)
        assertEquals("Autop. Central", i.road)
    }

    // ---- v1.19: viajes del 17-11-2026 ----

    @Test fun salidaNumeradaSinCalle() {
        val i = NavParser.parse(listOf("2,4 km · Toma la salida 11A hacia Salida", "Llegada: 09:29"))!!
        assertEquals("LEAVE_HIGHWAY_RIGHT_LANE", i.icon)
        assertEquals("Salida 11A", i.road)
    }

    @Test fun carrilIzquierdoGiroDerecha() {
        val i = NavParser.parse(listOf("600 m · Utiliza el carril izquierdo para girar a la derecha hacia Diag. Paraguay", "Llegada: 09:11"))!!
        assertEquals("QUITE_RIGHT", i.icon)
        assertEquals("Diag. Paraguay", i.road)
    }
}
