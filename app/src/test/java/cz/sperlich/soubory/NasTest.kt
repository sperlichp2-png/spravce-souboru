package cz.sperlich.soubory

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import kotlinx.coroutines.launch

/** Proti skutečnému OpenSSH serveru (na GitHubu ho připraví workflow). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class NasTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val heslo = System.getenv("NAS_TEST_HESLO").orEmpty()
    private fun p(h: String = heslo, id: String = "x") = Pripojeni(id, "Test", "127.0.0.1", 22, "nastest", h, "")

    private fun pripoj(): String {
        try { Nas.domov(ctx, p()) } catch (e: NeznamyServer) {
            assertTrue(e.otisk, e.otisk.startsWith("SHA256:"))
            Nas.potvrdit("x", e.otisk)
        }
        return Nas.domov(ctx, p())
    }

    @Before fun priprav() { assumeTrue(heslo.isNotEmpty()); Prubeh.zruseno = false; Nastaveni.skryte = false; Nastaveni.razeni = Razeni.NAZEV; Nas.odpojit("x"); File(ctx.filesDir, "known_hosts").delete() }

    @Test fun neznamyServerBezPotvrzeniNeprojde() {
        repeat(2) { try { Nas.domov(ctx, p()); throw AssertionError("připojil se bez potvrzení") } catch (e: NeznamyServer) {} }
        Nas.potvrdit("x", "SHA256:podvrh")
        try { Nas.domov(ctx, p()); throw AssertionError("přijal jiný otisk") } catch (e: NeznamyServer) {}
        pripoj(); Nas.odpojit("x"); assertTrue("podruhé už bez dotazu", Nas.domov(ctx, p()).isNotEmpty())
        try { Nas.domov(ctx, p("spatne", "y")); throw AssertionError() } catch (e: Exception) { assertEquals("Špatné jméno nebo heslo k NAS", chybaText(e)) }
    }

    @Test fun sdilenySouborRovnouNaNas() {
        val koren = Nas.spoj(pripoj(), "sdil-" + System.nanoTime()); Nas.novaSlozka(ctx, p(), Nas.rodic(koren), koren.substringAfterLast('/'))
        val u = android.net.Uri.parse("content://cizi/1")
        org.robolectric.Shadows.shadowOf(ctx.contentResolver).registerInputStreamSupplier(u) { "obsah".byteInputStream() }
        Schranka.nastav(listOf(Polozka.Uri(u, "Z chatu.pdf", 5)), false)
        assertTrue(kotlinx.coroutines.runBlocking { vlozitNaNas(ctx, p(), koren) })
        assertEquals(listOf("Z chatu.pdf" to 5L), Nas.seznam(ctx, p(), koren).map { it.jmeno to it.velikost })
        assertTrue(Schranka.polozky.isEmpty()); assertTrue(ctx.cacheDir.list()!!.none { it.startsWith("nasdilene") })
        Nas.smazat(ctx, p(), listOf(koren to true))
    }

    @Test fun hledaniNahledyAPrenosy() {
        val koren = Nas.spoj(pripoj(), "hled-" + System.nanoTime()); Nas.novaSlozka(ctx, p(), Nas.rodic(koren), koren.substringAfterLast('/'))
        val z = tmp.newFolder("Filmy"); File(z, "a/b").mkdirs(); File(z, "a/b/Příběh hraček.mkv").writeText("x"); File(z, ".skryte").writeText("x")
        val bmp = android.graphics.Bitmap.createBitmap(1200, 800, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.RED) }
        File(z, "foto.jpg").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }
        // Přenos běží přes vlastní spojení a schránka je hned volná
        Schranka.nastav(listOf(Polozka.Lok(z)), false)
        assertTrue(kotlinx.coroutines.runBlocking { vlozitNaNas(ctx, p(), koren) }); assertTrue(Schranka.polozky.isEmpty()); assertTrue(Prenosy.seznam.isEmpty())
        val vse = ArrayList<VzdSoubor>(); Nas.projdi(ctx, p(), koren, false, { true }) { vse += it }
        assertEquals(setOf("Filmy", "a", "b", "Příběh hraček.mkv", "foto.jpg"), vse.map { it.jmeno }.toSet())
        val zadne = ArrayList<VzdSoubor>(); Nas.projdi(ctx, p(), koren, false, { false }) { zadne += it }; assertEquals(0, zadne.size)
        val foto = vse.first { it.jmeno == "foto.jpg" }
        org.robolectric.Shadows.shadowOf(android.webkit.MimeTypeMap.getSingleton()).addExtensionMimeTypeMapping("jpg", "image/jpeg")
        assertTrue(Nas.nahled(ctx, p(), foto)!!.width in 300..512); assertEquals(null, Nas.nahled(ctx, p(), vse.first { it.slozka }))
        val f = Nas.fotka(ctx, p(), foto); assertEquals("foto.jpg", f.name); assertEquals(foto.velikost, f.length())
        // Podruhé z mezipaměti, i když na NAS už není
        Nas.smazat(ctx, p(), listOf(foto.cesta to false)); assertTrue(Nas.nahled(ctx, p(), foto) != null); assertEquals(f, Nas.fotka(ctx, p(), foto))
        Nas.zapomenNahledy(ctx); assertFalse(f.exists())
        // Zrušený přenos po sobě nic nenechá a okno s průběhem ho neovlivní
        val velky = tmp.newFile("velky.bin").apply { writeBytes(ByteArray(30_000_000)) }; Nas.nahrat(ctx, p(), listOf(velky), koren)
        val cil = tmp.newFolder("cil"); Schranka.nastav(listOf(Polozka.Vzd("x", "$koren/velky.bin", false)), false)
        PripojeniUloziste.proTest(listOf(p()))
        assertFalse(kotlinx.coroutines.runBlocking {
            val j = launch(kotlinx.coroutines.Dispatchers.Default) { while (true) { Prenosy.seznam.firstOrNull()?.let { if (it.podil > 0f) { it.zruseno = true; return@launch } }; kotlinx.coroutines.delay(1) } }
            vlozitDo(ctx, cil).also { j.cancel() }
        })
        assertEquals(0, cil.list()!!.size); assertFalse(Prubeh.zruseno)
        Schranka.nastav(listOf(Polozka.Vzd("x", "$koren/velky.bin", false)), true)
        assertTrue(kotlinx.coroutines.runBlocking { vlozitDo(ctx, cil) }); assertEquals(30_000_000L, File(cil, "velky.bin").length()); assertFalse("velky.bin" in Nas.jmena(ctx, p(), koren))
        Nas.smazat(ctx, p(), listOf(koren to true)); PripojeniUloziste.proTest(emptyList())
    }

    @Test fun sluzbaPrenosu() {
        // Prázdná fronta: naběhne do popředí a hned se sama ukončí
        val s = org.robolectric.Robolectric.buildService(PrenosService::class.java).create().startCommand(0, 1)
        val st = org.robolectric.Shadows.shadowOf(s.get()); assertTrue(st.lastForegroundNotification != null); assertTrue(st.isStoppedBySelf); s.destroy()
        val t = Prenos("Film.mkv"); Prenosy.seznam.add(t)
        val b = org.robolectric.Robolectric.buildService(PrenosService::class.java).create().startCommand(0, 1); val bs = org.robolectric.Shadows.shadowOf(b.get()); assertFalse(bs.isStoppedBySelf)
        b.get().onStartCommand(android.content.Intent().setAction("zrusit"), 0, 2); assertTrue(t.zruseno)
        Prenosy.seznam.clear(); PrenosService.konec(); assertTrue(bs.isStoppedBySelf); b.destroy(); PrenosService.konec()
    }

    @Test fun rozpracovaneSeUklidi() {
        val d = tmp.newFolder(); val t = Rozpracovane.nove(ctx, d).apply { writeText("půlka") }; File(d, "a.txt").writeText("jedna")
        Rozpracovane.uklid(ctx); assertFalse(t.exists()); assertTrue(File(d, "a.txt").exists())
        val u = Rozpracovane.nove(ctx, d).apply { writeText("dvě") }; assertEquals("a (1).txt", Rozpracovane.hotovo(ctx, u, File(d, "a.txt")).name); assertEquals("jedna", File(d, "a.txt").readText())
    }

    @Test fun kosNaNas() {
        val koren = Nas.spoj(pripoj(), "kos-" + System.nanoTime()); Nas.novaSlozka(ctx, p(), Nas.rodic(koren), koren.substringAfterLast('/'))
        val z = tmp.newFolder("Sbírka [1]"); File(z, "a*.txt").writeText("hvězda"); val f = tmp.newFile("foto.jpg").apply { writeText("jedna") }
        Nas.nahrat(ctx, p(), listOf(z, f), koren)
        fun jmena() = Nas.seznam(ctx, p(), koren).map { it.jmeno }
        val (v, neslo) = Nas.doKose(ctx, p(), listOf("$koren/Sbírka [1]", "$koren/foto.jpg")); assertEquals(0, neslo.size); assertEquals(2, v.size); assertEquals(0, jmena().size)
        val k = Nas.obsahKose(ctx, p()); assertEquals(setOf("$koren/Sbírka [1]", "$koren/foto.jpg"), k.map { it.puvodni }.toSet())
        // Obsazené jméno se při návratu nepřepíše
        f.writeText("druhá"); Nas.nahrat(ctx, p(), listOf(f), koren); Nas.obnovitZKose(ctx, p(), k)
        assertEquals(listOf("Sbírka [1]", "foto (1).jpg", "foto.jpg"), jmena().sorted())
        assertEquals("druhá", Nas.stahnoutDocasne(ctx, p(), "$koren/foto.jpg").readText()); assertEquals("hvězda", Nas.stahnoutDocasne(ctx, p(), "$koren/Sbírka [1]/a*.txt").readText())
        assertEquals(0, Nas.obsahKose(ctx, p()).size)
        // Nahrazení: staré do koše; přeskočení: beze změny
        f.writeText("třetí")
        fun vloz(k: Kolize) { Schranka.nastav(listOf(Polozka.Lok(f)), false); assertTrue(kotlinx.coroutines.runBlocking { vlozitNaNas(ctx, p(), koren, k, jmena().toSet()) }) }
        vloz(Kolize.PRESKOCIT); assertEquals("druhá", Nas.stahnoutDocasne(ctx, p(), "$koren/foto.jpg").readText())
        vloz(Kolize.NAHRADIT); assertEquals("třetí", Nas.stahnoutDocasne(ctx, p(), "$koren/foto.jpg").readText()); assertEquals(1, Nas.obsahKose(ctx, p()).size)
        // Systémové složky: nic se nestane a řekne se to
        assertEquals(listOf("/etc/hostname"), Nas.doKose(ctx, p(), listOf("/etc/hostname")).second)
        try { Nas.smazatZKose(ctx, p(), listOf(Nas.VKosi(koren, "foto.jpg", koren, true, 0))); throw AssertionError() } catch (e: IOException) {}
        Nas.smazatZKose(ctx, p(), Nas.obsahKose(ctx, p())); assertEquals(0, Nas.obsahKose(ctx, p()).size)
        Nas.mista(ctx, p()).forEach { println("MISTO $it") }
        assertEquals("Disk 9f3a", Nas.nazev("dev-disk-by-uuid-1234-9f3a")); assertEquals("Filmy", Nas.nazev("dev-disk-by-label-Filmy")); assertEquals("dev-x", Nas.nazev("dev-x"))
        Schranka.vycistit(); Nas.smazat(ctx, p(), listOf(koren to true))
    }

    @Test fun zalohaNaNas() {
        val koren = Nas.spoj(pripoj(), "zaloha-" + System.nanoTime()) + "/Můj telefon/DCIM"
        val z = tmp.newFolder("DCIM"); File(z, "Camera/a*").mkdirs()
        val foto = File(z, "Camera/a*/foto [1]?.jpg").apply { writeText("verze 1"); setLastModified(1_700_000_000_000) }
        val velke = File(z, "Camera/video.mp4").apply { writeBytes(kotlin.random.Random(1).nextBytes(12_000_000)) }
        File(z, ".skryty").writeText("x")
        var bezi = true
        fun cil() = NasCil(ctx, p(), koren) { bezi }
        fun zal(krok: (Long) -> Unit = {}, ocek: Boolean = false) = cil().use { c -> Zalohovani(z, c, { if (!bezi) throw Zruseno() }) { _, h, _ -> krok(h) }.zalohuj("id", ocek) }
        // Přerušení uprostřed: nic neúplného pod pravým jménem, příště naváže
        try { zal({ if (it > 3_000_000) bezi = false }); throw AssertionError() } catch (e: Zruseno) {}
        bezi = true
        cil().use { c -> assertFalse(c.existuje("Camera/video.mp4")); assertEquals(1, c.casti().size) }
        val prvni = ArrayList<Long>()
        val v = zal({ prvni += it }); assertEquals(v.chyby.toString(), 0, v.chyby.size)
        cil().use { c ->
            val s = c.seznam {}; assertEquals(setOf("Camera/video.mp4", "Camera/a*/foto [1]?.jpg"), s.keys); assertEquals(0, c.casti().size)
            val zpet = File(tmp.root, "zpet"); c.stahni("Camera/video.mp4", zpet) {}; assertTrue("navázaný soubor je shodný", zpet.readBytes().contentEquals(velke.readBytes()))
        }
        assertEquals(0, zal(ocek = true).souboru)
        // Změna: stará verze zůstane; smazání v telefonu zálohu nezmění
        foto.writeText("verze 2 delší"); assertTrue(velke.delete())
        assertEquals(1, zal(ocek = true).souboru)
        val verze = Nas.seznam(ctx, p(), "$koren/${CilZalohy.VERZE}"); assertEquals(1, verze.size)
        assertEquals("verze 1", Nas.stahnoutDocasne(ctx, p(), verze[0].cesta + "/Camera/a*/foto [1]?.jpg").readText())
        assertEquals("verze 2 delší", Nas.stahnoutDocasne(ctx, p(), "$koren/Camera/a*/foto [1]?.jpg").readText())
        // Obnova vrátí jen chybějící
        foto.writeText("rozepsáno")
        val o = cil().use { c -> Zalohovani(z, c, {}) { _, _, _ -> }.obnov() }
        assertEquals(1, o.souboru); assertEquals(12_000_000L, velke.length()); assertEquals("rozepsáno", foto.readText())
        // Odpojený disk (chybí značka) se pozná, zamčená složka se odmítne
        try { NasCil(ctx, p(), "$koren-jiny") { true }.use { c -> Zalohovani(z, c, {}) { _, _, _ -> }.zalohuj("id", true) }; throw AssertionError() } catch (e: ChybaProCloveka) {}
        Nas.novaSlozka(ctx, p(), koren, "_ZAMEK")
        try { NasCil(ctx, p(), "$koren/Camera") { true }.use { it.priprav() }; throw AssertionError() } catch (e: ChybaProCloveka) {}
        Nas.smazat(ctx, p(), listOf(Nas.rodic(Nas.rodic(koren)) to true))
    }

    @Test fun poChybeSeZasePripoji() {
        val koren = Nas.spoj(pripoj(), "ch-" + System.nanoTime()); Nas.novaSlozka(ctx, p(), Nas.rodic(koren), koren.substringAfterLast('/'))
        val f = File(tmp.newFolder(), "velky.bin").apply { writeBytes(ByteArray(20_000_000)) }
        Nas.nahrat(ctx, p(), listOf(f), koren)
        // Zrušený přenos nesmí připojení rozbít
        repeat(3) {
            Prubeh.zruseno = true
            try { Nas.stahnout(ctx, p(), listOf("$koren/velky.bin" to false), tmp.newFolder()); throw AssertionError() } catch (e: Zruseno) {}
            Prubeh.zruseno = false
            assertEquals(listOf("velky.bin"), Nas.seznam(ctx, p(), koren).map { it.jmeno })
        }
        // Chyba serveru ani restart SSH taky ne
        repeat(3) { try { Nas.seznam(ctx, p(), "$koren/neni"); throw AssertionError() } catch (e: com.jcraft.jsch.SftpException) {} }
        assertEquals(1, Nas.seznam(ctx, p(), koren).size)
        if (System.getenv("CI") != null) {
            ProcessBuilder("sudo", "pkill", "-u", "nastest").start().waitFor(); Thread.sleep(500)
            assertEquals(1, Nas.seznam(ctx, p(), koren).size)
        }
        val k = Nas.zjistiPricinu(ctx, p()); println(k); assertTrue(k.drop(1).all { it.first }); assertTrue(k.last().second.contains("jde otevřít"))
        val s = Nas.zjistiPricinu(ctx, p("spatne")); println(s.last()); assertFalse(s.last().first); assertTrue(s.last().second.contains("Špatné jméno nebo heslo"))
        val z = Nas.zjistiPricinu(ctx, p().copy(port = 1)); println(z.last()); assertTrue(z.last().second.contains("odmítá"))
        Nas.smazat(ctx, p(), listOf(koren to true))
    }

    @Test fun soubory() {
        val koren = Nas.spoj(pripoj(), "zk-" + System.nanoTime()); Nas.novaSlozka(ctx, p(), Nas.rodic(koren), koren.substringAfterLast('/'))
        fun jmena(c: String = koren) = Nas.seznam(ctx, p(), c).map { it.jmeno }
        val l = tmp.newFolder("žluťoučký [1]"); File(l, "a.txt").writeText("kůň"); File(l, "v.bin").writeBytes(ByteArray(3_000_000) { (it * 7).toByte() })
        Nas.nahrat(ctx, p(), listOf(l), koren); Nas.nahrat(ctx, p(), listOf(l), koren)
        assertEquals(setOf("žluťoučký [1]", "žluťoučký [1] (1)"), jmena().toSet())
        // Kopie v rámci NAS
        Nas.kopirovatVzdalene(ctx, p(), listOf("$koren/žluťoučký [1]" to true), p(), "$koren/žluťoučký [1] (1)", false)
        val d = Nas.stahnout(ctx, p(), listOf("$koren/žluťoučký [1] (1)/žluťoučký [1]" to true), tmp.newFolder()).single()
        assertEquals("kůň", File(d, "a.txt").readText()); assertTrue(File(d, "v.bin").readBytes().contentEquals(File(l, "v.bin").readBytes()))
        try { Nas.kopirovatVzdalene(ctx, p(), listOf("$koren/žluťoučký [1]" to true), p(), "$koren/žluťoučký [1]", true); throw AssertionError() } catch (e: IOException) {}
        // Hvězdička ve jménu smí smazat jen sebe
        listOf("a*.txt", "a1.txt", "a2.txt").forEach { Nas.nahrat(ctx, p(), listOf(tmp.newFile().let { f -> File(tmp.newFolder(), it).also { c -> f.copyTo(c) } }), koren) }
        Nas.smazat(ctx, p(), listOf("$koren/a*.txt" to false)); assertTrue(jmena().containsAll(listOf("a1.txt", "a2.txt"))); assertFalse("a*.txt" in jmena())
        try { Nas.prejmenovat(ctx, p(), "$koren/a1.txt", "a2.txt"); throw AssertionError() } catch (e: IOException) {}
        // Smazání odkazu na složku nesmí sáhnout na její obsah
        val ch = Nas.noveSpojeni(ctx, p()); ch.symlink("$koren/žluťoučký [1]", "$koren/odkaz"); ch.session.disconnect()
        assertTrue(Nas.seznam(ctx, p(), koren).first { it.jmeno == "odkaz" }.slozka)
        Nas.smazat(ctx, p(), listOf("$koren/odkaz" to true)); assertEquals(listOf("a.txt", "v.bin"), jmena("$koren/žluťoučký [1]"))
        // Zamčená složka na NAS celým kolem
        Nas.nahrat(ctx, p(), listOf(l), koren.let { Nas.novaSlozka(ctx, p(), it, "Zámek"); "$it/Zámek" })
        val s = SftpSklad("$koren/Zámek") { Nas.noveSpojeni(ctx, p()) }
        val (z, _) = Zamek.zaloz(s, "tri slova kun", ByteArray(3)); z.zasifrujVolne { _, _ -> }; assertTrue(z.smazOriginaly { _, _ -> }.chyby.isEmpty())
        assertEquals(setOf(Zamek.SLOZKA, Zamek.STRANKA), jmena("$koren/Zámek").toSet())
        assertTrue(Zamek.odemkni(s, "tri slova kun")!!.zrus { _, _ -> }.chyby.isEmpty()); s.zavri()
        assertEquals(listOf("a.txt", "v.bin"), jmena("$koren/Zámek/žluťoučký [1]"))
        assertTrue(Nas.misto(ctx, p(), koren)!!.first > 0)
        Nas.smazat(ctx, p(), listOf(koren to true)); assertFalse(koren.substringAfterLast('/') in jmena(Nas.rodic(koren)))
    }
}
