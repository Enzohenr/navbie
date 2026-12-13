package com.example.holaktm

import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Guarda cada viaje con navegación en un archivo de texto dentro del celular
 * (carpeta privada de la app: viajes/AAAA-MM-DD_HH-MM-SS.txt).
 *
 * El archivo lleva TODO el registro del viaje (cada texto de Maps, cada envío al
 * TFT, problemas y resumen), aunque no haya internet. Desde la app se pueden
 * elegir viajes y exportarlos en un .zip para mandárselos a Claude.
 */
object TripStore {

    @Volatile private var dir: File? = null
    @Volatile private var current: File? = null
    private val lock = Any()

    fun init(filesDir: File) {
        dir = File(filesDir, "viajes").apply { mkdirs() }
    }

    val recording: Boolean get() = current != null

    fun start(firstLine: String? = null) = synchronized(lock) {
        val d = dir ?: return
        val name = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date()) + ".txt"
        current = File(d, name).apply {
            writeText("# NavBie · viaje del ${SimpleDateFormat("dd-MM-yyyy HH:mm:ss", Locale.US).format(Date())}\n")
            if (!firstLine.isNullOrBlank()) appendText("$firstLine\n")
        }
    }

    fun append(line: String) = synchronized(lock) {
        try { current?.appendText(line + "\n") } catch (_: Exception) { }
    }

    fun stop() = synchronized(lock) { current = null }

    /** Viajes guardados, el más nuevo primero. */
    fun list(): List<File> =
        dir?.listFiles { f -> f.isFile && f.name.endsWith(".txt") }?.sortedByDescending { it.name } ?: emptyList()

    /** "15/11 13:54 · 10 min · 7,2 km" a partir del nombre y la línea RESUMEN. */
    fun label(f: File): String {
        val date = try {
            val d = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).parse(f.name.removeSuffix(".txt"))
            SimpleDateFormat("dd/MM HH:mm", Locale.US).format(d!!)
        } catch (_: Exception) { f.name }
        val summary = try {
            f.useLines { lines -> lines.firstOrNull { it.contains("RESUMEN viaje:") } }
                ?.substringAfter("RESUMEN viaje:")?.trim()
                ?.split(" · ")?.take(2)?.joinToString(" · ")
        } catch (_: Exception) { null }
        val live = if (f == current) " · grabando" else ""
        return "$date · ${summary ?: "sin resumen"}$live"
    }

    /** Escribe los viajes elegidos en un .zip. Devuelve cuántos se exportaron. */
    fun exportZip(files: List<File>, out: OutputStream): Int {
        var n = 0
        ZipOutputStream(out).use { zip ->
            for (f in files) {
                zip.putNextEntry(ZipEntry(f.name))
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                n++
            }
        }
        return n
    }

    fun delete(files: List<File>): Int = files.count { it != current && it.delete() }
}
