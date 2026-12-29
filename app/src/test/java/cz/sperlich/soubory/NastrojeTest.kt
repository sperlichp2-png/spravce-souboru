package cz.sperlich.soubory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NastrojeTest {
    @get:Rule val slozka = TemporaryFolder()
    private val nic: Krok = { _, _ -> }

    private fun zip(vararg p: Pair<String, ByteArray>): File {
        val f = slozka.newFile()
        ZipOutputStream(f.outputStream()).use { z -> p.forEach { (j, b) -> z.putNextEntry(ZipEntry(j)); z.write(b); z.closeEntry() } }
        return f
    }

    private fun selze(blok: () -> Unit) {
        try { blok() } catch (e: IOException) { return }
        throw AssertionError("mělo selhat")
    }

    @Test fun archivTamAZpet() {
        val d = slozka.newFolder("Fotky léto")
        File(d, "a/b").mkdirs(); File(d, "prázdná").mkdir()
        File(d, "a/b/žluťoučký.txt").writeText("kůň"); File(d, "velky.bin").writeBytes(ByteArray(3_000_000) { (it * 31 shr 3).toByte() })
        val kam = slozka.newFolder()
        val z = Archiv.zabal(listOf(d), kam, "x.zip", nic)
        val r = Archiv.rozbal(z, kam, "ven", nic)
        assertEquals("kůň", File(r, "Fotky léto/a/b/žluťoučký.txt").readText())
        assertTrue(File(r, "Fotky léto/velky.bin").readBytes().contentEquals(File(d, "velky.bin").readBytes()))
        assertTrue(File(r, "Fotky léto/prázdná").isDirectory)
        assertEquals("ven (1)", Archiv.rozbal(z, kam, "ven", nic).name)
        assertTrue(kam.list()!!.none { it.startsWith(".") })
    }

    @Test fun zipSlip() {
        for (j in listOf("../venku.txt", "a/../../venku.txt", "/etc/venku", "..\\venku.txt", "C:\\venku.txt")) {
            val kam = slozka.newFolder()
            selze { Archiv.rozbal(zip(j to "x".toByteArray()), kam, "ven", nic) }
            assertEquals(0, kam.list()!!.size)
        }
        assertFalse(File(slozka.root, "venku.txt").exists())
    }

    @Test fun zipBomba() {
        val f = slozka.newFile()
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("nuly")); val b = ByteArray(1 shl 20); repeat(300) { z.write(b) }; z.closeEntry()
        }
        val kam = slozka.newFolder()
        selze { Archiv.rozbal(f, kam, "ven", nic) }
        // Lživá velikost v seznamu archivu
        val b = f.readBytes()
        val cd = (b.size - 22 downTo 0).first { b[it] == 0x50.toByte() && b[it + 1] == 0x4b.toByte() && b[it + 2] == 1.toByte() && b[it + 3] == 2.toByte() }
        b[cd + 24] = 10; b[cd + 25] = 0; b[cd + 26] = 0; b[cd + 27] = 0
        f.writeBytes(b)
        selze { Archiv.rozbal(f, kam, "ven", nic) }
        assertEquals(0, kam.list()!!.size)
    }

    @Test fun zruseniRozbalovaniUklidi() {
        val z = zip("a" to ByteArray(500_000), "b" to ByteArray(500_000))
        val kam = slozka.newFolder()
        try { Archiv.rozbal(z, kam, "ven") { h, _ -> if (h > 400_000) throw IllegalStateException() } } catch (_: IllegalStateException) {}
        assertEquals(0, kam.list()!!.size)
    }

    @Test fun poskozenyArchiv() {
        val z = zip("a.txt" to ByteArray(100_000) { it.toByte() })
        val b = z.readBytes(); b[60] = (b[60] + 1).toByte(); z.writeBytes(b)
        val kam = slozka.newFolder()
        selze { Archiv.rozbal(z, kam, "ven", nic) }
        assertEquals(0, kam.list()!!.size)
    }

    @Test fun prejmenovani() {
        val d = slozka.newFolder()
        listOf("a.txt", "b.txt", "c.txt").forEach { File(d, it).writeText(it) }
        val p = navrhPrejmenovani(listOf("a.txt" to "2026-01-01", "b.txt" to "2026-01-02"), d.list()!!.toSet(), "Foto {n} {datum}", "", "", 9)
        assertEquals(listOf("Foto 09 2026-01-01.txt", "Foto 10 2026-01-02.txt"), p.map { it.na })
        assertNotNull(navrhPrejmenovani(listOf("a.txt" to ""), d.list()!!.toSet(), "{nazev}", "a", "C", 1)[0].chyba)
        assertNotNull(navrhPrejmenovani(listOf("a.txt" to "", "b.txt" to ""), emptySet(), "x", "", "", 1)[0].chyba)
        assertNotNull(navrhPrejmenovani(listOf("a.txt" to ""), emptySet(), "../{nazev}", "", "", 1)[0].chyba)
        assertEquals("{n}.txt", navrhPrejmenovani(listOf("{n}.txt" to ""), emptySet(), "{nazev}", "", "", 1)[0].na)
        proved(d, listOf(Prejmenovani("a.txt", "b.txt", null), Prejmenovani("b.txt", "a.txt", null)))
        assertEquals("b.txt", File(d, "a.txt").readText()); assertEquals("a.txt", File(d, "b.txt").readText())
        selze { proved(d, listOf(Prejmenovani("a.txt", "z.txt", null), Prejmenovani("b.txt", "c.txt", null))) }
        assertEquals(setOf("a.txt", "b.txt", "c.txt"), d.list()!!.toSet())
        assertEquals("b.txt", File(d, "a.txt").readText())
    }

    @Test fun duplicitySoubory() {
        val d = slozka.newFolder()
        val x = ByteArray(200_000) { (it % 251).toByte() }
        File(d, "1").writeBytes(x); File(d, "2").writeBytes(x); File(d, "3").writeBytes(x.copyOf().also { it[150_000] = 9 }); File(d, "p1").writeText(""); File(d, "p2").writeText("")
        File(d, "1").setLastModified(2_000_000); File(d, "2").setLastModified(1_000_000)
        assertEquals(listOf(listOf("2", "1")), duplicity(d.listFiles()!!.toList(), nic).map { g -> g.map { it.name } })
    }

    @Test fun texty() {
        val f = slozka.newFile("t.txt")
        f.writeBytes("řádek\r\ndva".toByteArray(java.nio.charset.Charset.forName("windows-1250")))
        val t = nactiText(f)
        assertEquals("řádek\ndva", t.text)
        ulozText(f, t.text + "!", t)
        assertTrue(f.readBytes().contentEquals("řádek\r\ndva!".toByteArray(java.nio.charset.Charset.forName("windows-1250"))))
        selze { ulozText(f, "x", t) } // mezitím změněný
        selze { ulozText(f, "🐴", nactiText(f)) }
        f.writeBytes(byteArrayOf(1, 0, 2)); selze { nactiText(f) }
    }

    @Test fun jmena() {
        assertNull(chybaJmena("Foto 1.jpg")); listOf("", "..", "a/b", "a\\b", "a\nb", "x".repeat(300)).forEach { assertNotNull(chybaJmena(it)) }
        assertEquals("passwd", bezpecneSdileneJmeno("../../etc/passwd")); assertEquals("nomedia", bezpecneSdileneJmeno(".nomedia"))
        assertEquals("soubor", bezpecneSdileneJmeno("..")); assertEquals("a_b", bezpecneSdileneJmeno("a:b"))
        assertEquals(listOf("Foto2", "foto10", "Řeka"), listOf("Řeka", "foto10", "Foto2").sortedWith(PRIROZENE))
        assertFalse(sftpJmenoOk("../x")); assertFalse(sftpJmenoOk("..")); assertTrue(sftpJmenoOk("..x"))
        assertEquals("\\*.jpg", sftpUvod("*.jpg"))
    }
}
