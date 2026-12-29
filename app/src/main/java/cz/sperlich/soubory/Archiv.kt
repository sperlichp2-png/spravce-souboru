package cz.sperlich.soubory

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class PolArchivu(val cesta: String, val slozka: Boolean, val velikost: Long)

/** ZIP. Archiv může být z internetu, proto se nevěří jménům ani velikostem, které v něm stojí. */
object Archiv {
    private const val MAX_POLOZEK = 100_000
    private const val MAX_HLOUBKA = 60
    /** Od téhle velikosti se kontroluje, jestli poměr rozbalení není nesmyslný (zip bomba). */
    private const val BOMBA_OD = 200L shl 20
    private const val BOMBA_POMER = 200

    private fun otevri(zip: File): ZipFile {
        try {
            return ZipFile(zip)
        } catch (e: IllegalArgumentException) {
            // Staré archivy z Windows nemají jména v UTF-8.
            return ZipFile(zip, runCatching { java.nio.charset.Charset.forName("IBM852") }.getOrDefault(Charsets.ISO_8859_1))
        } catch (e: ZipException) {
            throw IOException("Archiv je poškozený nebo má nebezpečná jména: ${e.message}")
        }
    }

    /** Bezpečná relativní cesta položky. Vyhodí chybu, kdyby mířila mimo cílovou složku. */
    fun cesta(jmeno: String): String {
        val c = jmeno.replace('\\', '/')
        if (c.startsWith("/") || Regex("^[A-Za-z]:").containsMatchIn(c) || '\u0000' in c) throw IOException("Archiv obsahuje nebezpečnou cestu: $jmeno")
        val casti = c.split('/').filter { it.isNotEmpty() && it != "." }
        if (casti.any { it == ".." }) throw IOException("Archiv obsahuje nebezpečnou cestu: $jmeno")
        if (casti.isEmpty() || casti.size > MAX_HLOUBKA) throw IOException("Archiv obsahuje neplatnou cestu")
        return casti.joinToString("/") { it.replace(Regex("""[:*?"<>|\p{Cntrl}]"""), "_") }
    }

    fun seznam(zip: File): List<PolArchivu> = otevri(zip).use { z ->
        if (z.size() > MAX_POLOZEK) throw IOException("Archiv má moc položek")
        z.entries().asSequence().map { PolArchivu(cesta(it.name), it.isDirectory, it.size.coerceAtLeast(0)) }.toList()
    }

    /** Rozbalí do nové složky v [kam]; dokud není všechno hotové a ověřené, je složka skrytá pod dočasným jménem. */
    fun rozbal(zip: File, kam: File, jmenoSlozky: String, krok: Krok): File {
        val tmp = File(kam, ".rozbaluji-" + UUID.randomUUID().toString().take(8))
        if (!tmp.mkdirs()) throw IOException("Do téhle složky nejde zapisovat")
        try {
            otevri(zip).use { z ->
                if (z.size() > MAX_POLOZEK) throw IOException("Archiv má moc položek")
                val pol = z.entries().asSequence().toList()
                val celkem = pol.sumOf { it.size.coerceAtLeast(0) }
                if (celkem > BOMBA_OD && celkem / zip.length().coerceAtLeast(1) > BOMBA_POMER) throw IOException("Archiv vypadá jako zip bomba, nerozbaluji ho")
                if (celkem > kam.usableSpace - (50L shl 20)) throw IOException("Není dost volného místa")
                val koren = tmp.canonicalPath + File.separator
                var hotovo = 0L
                val buf = ByteArray(128 * 1024)
                for (e in pol) {
                    krok(hotovo, celkem)
                    val c = File(tmp, cesta(e.name))
                    if (!(c.canonicalPath + File.separator).startsWith(koren)) throw IOException("Archiv obsahuje nebezpečnou cestu: ${e.name}")
                    if (e.isDirectory) {
                        if (!c.isDirectory && !c.mkdirs()) throw IOException("Nelze vytvořit složku ${c.name}")
                        continue
                    }
                    c.parentFile!!.let { if (!it.isDirectory && !it.mkdirs()) throw IOException("Nelze vytvořit složku ${it.name}") }
                    if (c.exists()) throw IOException("Archiv má dvakrát stejné jméno: ${e.name}")
                    val vstup = try { z.getInputStream(e) } catch (x: ZipException) { throw IOException("Archiv je zaheslovaný nebo používá neznámou kompresi") }
                    var n = 0L
                    (vstup ?: throw IOException("${e.name} nejde přečíst")).use { i ->
                        FileOutputStream(c).use { o ->
                            while (true) {
                                val r = i.read(buf)
                                if (r < 0) break
                                n += r
                                if (e.size >= 0 && n > e.size) throw IOException("Položka ${e.name} je větší, než archiv uvádí")
                                if (n > BOMBA_OD && n / zip.length().coerceAtLeast(1) > BOMBA_POMER) throw IOException("Archiv vypadá jako zip bomba, nerozbaluji ho")
                                o.write(buf, 0, r)
                                hotovo += r
                                krok(hotovo, celkem)
                            }
                        }
                    }
                    if (e.size >= 0 && n != e.size) throw IOException("${e.name} se nerozbalil celý")
                    if (e.time > 0) c.setLastModified(e.time)
                }
            }
            val cil = volne(kam, jmenoSlozky)
            if (!tmp.renameTo(cil)) throw IOException("Rozbalenou složku nejde přejmenovat")
            return cil
        } catch (e: ZipException) {
            tmp.deleteRecursively()
            throw IOException("Archiv je poškozený nebo zaheslovaný: ${e.message}")
        } catch (e: Throwable) {
            tmp.deleteRecursively()
            throw e
        }
    }

    fun volne(dir: File, jmeno: String): File {
        val t = jmeno.lastIndexOf('.')
        val z = if (t > 0) jmeno.substring(0, t) else jmeno
        val p = if (t > 0) jmeno.substring(t) else ""
        var f = File(dir, jmeno)
        var i = 1
        while (f.exists()) f = File(dir, "$z (${i++})$p")
        return f
    }

    /** Zabalí soubory a složky; hotový archiv se před zveřejněním celý přečte a zkontroluje. */
    fun zabal(zdroje: List<File>, kam: File, jmeno: String, krok: Krok): File {
        val tmp = File(kam, ".balim-" + UUID.randomUUID().toString().take(8) + ".zip")
        try {
            val celkem = zdroje.sumOf { z -> z.walkTopDown().filter { it.isFile }.sumOf { it.length() } }.coerceAtLeast(1)
            var hotovo = 0L
            var pocet = 0
            val buf = ByteArray(128 * 1024)
            FileOutputStream(tmp).use { fo ->
                ZipOutputStream(BufferedOutputStream(fo, 1 shl 16)).use { zo ->
                    fun pridej(f: File, c: String) {
                        krok(hotovo, celkem)
                        if (f.isDirectory) {
                            zo.putNextEntry(ZipEntry("$c/").apply { time = f.lastModified() }); zo.closeEntry(); pocet++
                            (f.listFiles() ?: throw IOException("Složku ${f.name} nejde přečíst")).sortedBy { it.name }.forEach { pridej(it, "$c/${it.name}") }
                            return
                        }
                        zo.putNextEntry(ZipEntry(c).apply { time = f.lastModified() })
                        f.inputStream().use { i ->
                            while (true) {
                                val r = i.read(buf)
                                if (r < 0) break
                                zo.write(buf, 0, r)
                                hotovo += r
                                krok(hotovo, celkem)
                            }
                        }
                        zo.closeEntry(); pocet++
                    }
                    zdroje.forEach { pridej(it, it.name) }
                    zo.finish()
                    zo.flush()
                    fo.fd.sync()
                }
            }
            ZipFile(tmp).use { z ->
                if (z.size() != pocet) throw IOException("Kontrola archivu neprošla")
                // Čtení ověří kontrolní součty všech položek.
                for (e in z.entries()) if (!e.isDirectory) z.getInputStream(e).use { i -> while (i.read(buf) >= 0) krok(hotovo, celkem) }
            }
            val cil = volne(kam, jmeno)
            if (!tmp.renameTo(cil)) throw IOException("Archiv nejde uložit")
            return cil
        } finally {
            tmp.delete()
        }
    }
}
