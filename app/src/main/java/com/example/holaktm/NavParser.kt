package com.example.holaktm

import java.text.Normalizer

/** Una indicación de navegación lista para dibujar en el TFT. */
data class NavInfo(
    val icon: String,          // nombre de figura del TFT (QUITE_RIGHT, RAB_SECT_8_RH, ...)
    val distValue: String?,    // "350", "1,2"
    val distUnit: String?,     // "m", "km"
    val road: String?,         // calle o destino de la maniobra
    val eta: String?,          // "13:05"
    val remaining: String?,    // "12 km"
    val minutes: Int? = null,  // minutos que faltan
    val raw: List<String> = emptyList(), // textos originales de la notificación
    val rerouting: Boolean = false,
)

/**
 * Lee el texto de la notificación de Google Maps / Waze (en español o inglés)
 * y lo traduce a una [NavInfo]. No depende de qué campo trae qué cosa:
 * junta todos los textos, separa el resumen del viaje (min · km · llegada)
 * y busca la frase de la maniobra.
 */
object NavParser {

    private val SPLIT = Regex("""\s*[·•|\n]\s*""")
    private val DIST = Regex("""(\d+(?:[.,]\d+)?)\s*(km|m|mi|ft)\b""", RegexOption.IGNORE_CASE)
    private val TIME = Regex("""\b(\d{1,2}:\d{2})\b""")
    private val SUMMARY = Regex("""\b(min|h|hr|horas?|llegada|eta|arrival|restantes?)\b""", RegexOption.IGNORE_CASE)
    private val ORDINAL = Regex("""\b(\d{1,2})\s*(?:\.?\s*[aª°º]|st|nd|rd|th)?\s*(?:salida|exit)""", RegexOption.IGNORE_CASE)
    /** Palabras que anteceden al nombre de la calle, en orden de preferencia. */
    private val ROAD_KEYWORDS = listOf(
        "hacia", "en direccion a", "en dirección a", "por", "towards", "toward", "onto",
        "en", "on", "to", "al", "a"
    )

    fun parse(fields: List<String?>): NavInfo? {
        val clean = fields.filterNotNull()
            .map { normalizeSpaces(it).trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (clean.isEmpty()) return null

        val joined = clean.joinToString(" | ")
        val sj = simple(joined)
        // Casos especiales que Maps manda sin maniobra
        if (sj.contains("iniciando")) return NavInfo("START", null, null, "Iniciando ruta", null, null)
        Regex("""(?i)(llegando|has llegado|arriving)\s*\|?\s*(?:a |al |to )?(.*)$""").find(joined)?.let { m ->
            val dest = m.groupValues[2].trim().trimStart('|', ' ').ifBlank { "Destino" }
            return NavInfo("END", null, null, dest, null, null)
        }

        val summary = clean.filter { SUMMARY.containsMatchIn(it) && maneuverOf(it) == null }
        val segments = (clean - summary.toSet()).flatMap { it.split(SPLIT) }
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()

        val instruction = segments.firstOrNull { maneuverOf(it) != null }
        val rerouting = listOf("recalcul", "redirig", "rerout", "calcular la ruta", "nueva ruta").any { sj.contains(it) }
        // Cuadra final: Maps manda solo "160 m · Dr. Ejemplo 100" (distancia + dirección, sin giro)
        val finalBlock = instruction == null && !rerouting &&
            segments.any { DIST.matchEntire(it) != null } &&
            segments.any { DIST.matchEntire(it) == null && TIME.find(it) == null }
        val icon = instruction?.let { maneuverOf(it) }
            ?: if (rerouting) "UNDEFINED" else if (finalBlock) "END" else return null

        // Distancia a la maniobra: un segmento que sea solo distancia, o la que venga en la frase
        val distMatch = segments.firstNotNullOfOrNull { s -> DIST.matchEntire(s.removePrefix("En ").removePrefix("In ").trim()) }
            ?: instruction?.let { DIST.find(it) }
        // "Toma la salida 11A hacia Salida" → la calle no dice nada; mejor "Salida 11A"
        val exitNo = instruction?.let { Regex("""\bsalida\s+(\d+[A-Za-z]?)\b""", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
        val road = instruction?.let { roadOf(it) }.let { r ->
            if (exitNo != null && (r == null || r.equals("salida", ignoreCase = true))) "Salida $exitNo" else r
        }
            ?: segments.firstOrNull { it != instruction && maneuverOf(it) == null && DIST.matchEntire(it) == null }

        val summaryText = summary.joinToString(" · ")
        return NavInfo(
            icon = icon,
            distValue = distMatch?.groupValues?.get(1)?.replace('.', ','),
            distUnit = distMatch?.groupValues?.get(2)?.lowercase(),
            road = road?.take(60),
            eta = TIME.find(summaryText)?.groupValues?.get(1),
            remaining = DIST.find(summaryText)?.let { "${it.groupValues[1].replace('.', ',')} ${it.groupValues[2].lowercase()}" },
            rerouting = rerouting,
            minutes = minutesOf(summaryText),
        )
    }

    /** "1 h 5 min" → 65, "34 min" → 34 */
    fun minutesOf(text: String): Int? {
        val h = Regex("""(\d+)\s*(?:h|hr|hrs|hora|horas)\b""", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.toIntOrNull()
        val m = Regex("""(\d+)\s*(?:min|mins|minutos?)\b""", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.toIntOrNull()
        if (h == null && m == null) return null
        return (h ?: 0) * 60 + (m ?: 0)
    }

    /** Devuelve el nombre de figura del TFT para una frase, o null si no es una maniobra. */
    fun maneuverOf(text: String): String? {
        val t = simple(text)
        // "derech"/"izquierd": también "carril derecho / izquierdo"
        val right = t.contains("derech") || t.contains("right")
        val left = t.contains("izquierd") || t.contains("left")
        val side = if (left && !right) "LEFT" else "RIGHT"

        return when {
            t.contains("rotonda") || t.contains("glorieta") || t.contains("roundabout") -> {
                val exit = ORDINAL.find(t)?.groupValues?.get(1)?.toIntOrNull()
                    ?: ordinalWord(t) ?: 2
                // Tráfico por la derecha (Chile): salida 1 ≈ 90° a la derecha, 2 ≈ recto, 3 ≈ izquierda
                val sect = (exit * 4).coerceIn(1, 16)
                "RAB_SECT_${sect}_RH"
            }
            t.contains("llegaste") || t.contains("has llegado") || t.contains("llegaras") ||
                t.contains("destino") && (t.contains("llega") || t.contains("esta")) ||
                t.contains("arrive") || t.contains("destination") -> "END"
            t.contains("cambio de sentido") || t.contains("media vuelta") || t.contains("vuelta en u") ||
                t.contains("u-turn") || t.contains("u turn") -> "UTURN_$side"
            (t.contains("salida") || t.contains("exit") || t.contains("take the ramp") || t.contains("rampa")) &&
                !t.contains("rotonda") -> "LEAVE_HIGHWAY_${side}_LANE"
            t.contains("incorpora") || t.contains("merge") -> "ENTER_HIGHWAY_${side}_LANE"
            t.contains("ferry") || t.contains("transbordador") -> "FERRY"
            t.contains("mantente") || t.contains("mantenerse") || t.contains("keep") ->
                if (right || left) "KEEP_$side" else "KEEP_MIDDLE"
            t.contains("levemente") || t.contains("ligeramente") || t.contains("slight") -> "LIGHT_$side"
            t.contains("bruscamente") || t.contains("cerrada") || t.contains("sharp") -> "HEAVY_$side"
            (t.contains("gira") || t.contains("dobla") || t.contains("vira") || t.contains("turn")) && (right || left) ->
                "QUITE_$side"
            t.contains("continua") || t.contains("sigue") || t.contains("recto") || t.contains("continue") ||
                t.contains("straight") -> "GO_STRAIGHT"
            // HEAD_TO en este TFT es un peatón: para la moto usamos la flecha recta
            t.contains("dirigete") || t.contains("head ") ||
                t.contains("sal del aparcamiento") || t.contains("sal del estacionamiento") -> "GO_STRAIGHT"
            else -> null
        }
    }

    private fun roadOf(instruction: String): String? {
        // Quita la distancia del comienzo ("En 300 m, gira...")
        val noDist = instruction.replace(DIST, "").trim().trimStart(',', ' ')
        val found = ROAD_KEYWORDS.firstNotNullOfOrNull { kw ->
            Regex("""(?i)\b${Regex.escape(kw)}\s+(.+)$""").find(noDist)?.groupValues?.get(1)
        }
        return found
            ?.replace(Regex("""^(la|el|derecha|izquierda|right|left)\s+""", RegexOption.IGNORE_CASE), "")
            ?.replace(Regex("""/.*$"""), "") // "Autop. Central/Ruta 5" → "Autop. Central"
            ?.replace(Regex("""\s+(durante|for|y luego|then)\b.*$""", RegexOption.IGNORE_CASE), "")
            ?.trim()
            ?.takeIf { it.isNotBlank() && simple(it) !in setOf("derecha", "izquierda", "right", "left") }
    }

    private fun ordinalWord(t: String): Int? = listOf(
        "primera" to 1, "first" to 1, "segunda" to 2, "second" to 2, "tercera" to 3, "third" to 3,
        "cuarta" to 4, "fourth" to 4
    ).firstOrNull { t.contains(it.first) }?.second

    private val ABBR = listOf(
        "Avenida" to "Av.", "General" to "Gral.", "Presidente" to "Pdte.", "Santa" to "Sta.",
        "Santo" to "Sto.", "Doctor" to "Dr.", "Carretera" to "Ctra.", "Autopista" to "Aut.",
        "Pasaje" to "Psje.", "Camino" to "Cno.", "Libertador" to "Lib.", "Capitán" to "Cap.",
        "Coronel" to "Cnel.", "Monseñor" to "Mons.", "Almirante" to "Alm."
    )

    /**
     * Calle abreviada y cortada en palabras completas para que quepa en
     * una línea de letra chica del TFT (~20 caracteres).
     */
    fun shortRoad(road: String?, max: Int = 20): String? {
        if (road.isNullOrBlank()) return null
        var r = road.trim().replace(Regex("""^(Calle|Street)\s+""", RegexOption.IGNORE_CASE), "")
        for ((long, short) in ABBR) r = r.replace(Regex("""\b$long\b""", RegexOption.IGNORE_CASE), short)
        if (r.length <= max) return r
        val words = r.split(" ")
        val out = StringBuilder()
        for (w in words) {
            val next = if (out.isEmpty()) w else "$out $w"
            if (next.length > max) break
            out.clear(); out.append(next)
        }
        return if (out.isEmpty()) r.take(max - 1) + "." else out.toString()
    }

    /** Minúsculas y sin tildes, para comparar frases. */
    fun simple(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("""\p{Mn}+"""), "")

    /** Google Maps usa espacios especiales en "300 m" y "10:40". */
    fun normalizeSpaces(s: String): String =
        s.replace(Regex("""[      　]"""), " ").replace("​", "")
}
