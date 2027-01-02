package cz.sperlich.soubory

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import cz.sperlich.soubory.ui.DomuData
import cz.sperlich.soubory.ui.DomuObsah
import cz.sperlich.soubory.ui.Tema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Projde hlavní obrazovky se skutečnými soubory a uloží snímky do app/build/snimky. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "cs-w411dp-h891dp-xhdpi")
class ObrazovkyTest {
    @get:Rule val c = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var d: File

    @Before fun priprav() {
        shadowOf(MimeTypeMap.getSingleton()).apply {
            addExtensionMimeTypeMapping("jpg", "image/jpeg"); addExtensionMimeTypeMapping("mp4", "video/mp4"); addExtensionMimeTypeMapping("pdf", "application/pdf")
        }
        Nav.zasobnik.clear(); Nav.zasobnik.add(Obr.Domu); Schranka.vycistit()
        Nastaveni.vzhled = Vzhled.SVETLY; Nastaveni.mrizka = false; Nastaveni.razeni = Razeni.NAZEV; Nastaveni.skryte = false
        d = tmp.newFolder("Úložiště")
        listOf("Dokumenty/Smlouvy", "Dovolená 2026", "Hudba", "Tajné/_ZAMEK").forEach { File(d, it).mkdirs() }
        File(d, "Dovolená 2026/kopie faktury.pdf").writeBytes(ByteArray(90_000) { (it % 200).toByte() })
        File(d, "Faktura leden.pdf").writeBytes(ByteArray(90_000) { (it % 200).toByte() })
        File(d, "Poznámky.txt").writeText("Nákup:\n- mléko\n- chleba")
        File(d, "Foto 2.jpg").writeBytes(obrazek(Color.rgb(200, 120, 60))); File(d, "Foto 10.jpg").writeBytes(obrazek(Color.rgb(60, 140, 160)))
        File(d, "Prázdniny.mp4").writeBytes(ByteArray(300_000)); File(d, "zaloha.apk").writeBytes(ByteArray(40_000) { 7 })
        Archiv.zabal(listOf(File(d, "Dovolená 2026"), File(d, "Poznámky.txt")), d, "Archiv.zip") { _, _ -> }
    }

    private fun obrazek(barva: Int): ByteArray {
        val b = Bitmap.createBitmap(300, 220, Bitmap.Config.ARGB_8888); Canvas(b).drawColor(barva)
        return java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    private fun snimek(jmeno: String, v: android.view.View = c.activity.window.decorView) {
        c.waitForIdle()
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        c.runOnUiThread { v.draw(Canvas(b)) }
        val f = File("build/snimky").apply { mkdirs() }
        // Zmenšená kopie do záznamu běhu, ať jde prohlédnout i bez stahování.
        val m = Bitmap.createScaledBitmap(b, b.width / 2, b.height / 2, true)
        val bo = java.io.ByteArrayOutputStream().also { m.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
        java.util.Base64.getEncoder().encodeToString(bo).chunked(4000).forEach { println("SNIMEK $jmeno $it") }
        File(f, "$jmeno.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun ukaz(o: Obr) {
        Nav.jdi(o)
        c.setContent { Tema { Surface { Hlavni() } } }
    }

    private fun cekej(text: String) = pockej { c.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    private fun pockej(podminka: () -> Boolean) = c.waitUntil(15_000) { shadowOf(Looper.getMainLooper()).idle(); podminka() }

    private fun domu() = DomuData(
        listOf(Svazek("Hlavní úložiště", d, 256_000_000_000, 91_000_000_000, false), Svazek("SD karta", File(d, "Hudba"), 128_000_000_000, 80_000_000_000, true)),
        listOf(Druh.OBRAZEK to 38_000_000_000, Druh.VIDEO to 61_000_000_000, Druh.AUDIO to 6_000_000_000, Druh.DOKUMENT to 2_500_000_000),
        listOf(File(d, "Foto 2.jpg"), File(d, "Foto 10.jpg")), 1_200_000_000
    )

    @Test fun domovska() {
        c.setContent { Tema { Surface { DomuObsah(domu()) } } }
        cekej("volných"); c.onNodeWithText("Trezor").assertExists(); snimek("01-domu")
    }

    @Test fun domovskaTmava() {
        Nastaveni.vzhled = Vzhled.TMAVY
        c.setContent { Tema { Surface { DomuObsah(domu()) } } }
        cekej("volných"); snimek("02-domu-tmavy")
    }

    @Test fun slozkaVyberASchranka() {
        val o = Obr.Slozka(d, "Hlavní úložiště"); ukaz(o)
        cekej("Faktura leden"); snimek("03-slozka")
        c.onNodeWithText("Dokumenty").performClick(); cekej("Smlouvy"); snimek("04-podslozka")
        c.onNodeWithText("Hlavní úložiště").performClick(); cekej("Faktura leden")
        c.onNodeWithText("Dokumenty").performTouchInput { longClick() }
        cekej("Přesunout do trezoru"); c.onNodeWithText("Zamknout složku").assertExists(); c.onNodeWithText("Vybrat další položky").performClick()
        pockej { c.onAllNodesWithText("Přesunout do trezoru").fetchSemanticsNodes().isEmpty() }
        c.onNodeWithText("Hudba").performTouchInput { longClick() }
        c.waitForIdle(); assertEquals(3, o.vybrane.size); snimek("05-vyber")
        c.onNodeWithContentDescription("Zrušit výběr").performClick()
        c.onNodeWithText("Poznámky.txt").performTouchInput { longClick() }; cekej("Vybrat další položky")
        c.onNodeWithText("Vybrat další položky").performClick(); pockej { c.onAllNodesWithText("Kopírovat").fetchSemanticsNodes().size == 1 }
        c.onNodeWithText("Kopírovat").performClick()
        c.onNodeWithText("Hudba").performClick(); cekej("Prázdná složka")
        c.onNodeWithText("Vložit sem").performClick()
        pockej { File(d, "Hudba/Poznámky.txt").exists() }
        assertTrue(File(d, "Poznámky.txt").exists())
    }

    @Test fun galerieSlozky() {
        Nastaveni.alba = false
        val cam = File(d, "DCIM/Camera").apply { mkdirs() }; val wa = File(d, "WhatsApp Images").apply { mkdirs() }
        val barvy = listOf(Color.rgb(200, 90, 60), Color.rgb(60, 140, 160), Color.rgb(120, 160, 60), Color.rgb(150, 90, 170))
        val l = (0..5).map { i -> File(if (i % 3 == 0) wa else cam, "foto$i.jpg").apply { writeBytes(obrazek(barvy[i % 4])) } }
            .mapIndexed { i, f -> MSoubor(f, f.name, f.length(), System.currentTimeMillis() - i * 1000L, "image/jpeg") }
        org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("media", object : android.content.ContentProvider() {
            override fun onCreate() = true
            override fun query(u: android.net.Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): android.database.Cursor =
                android.database.MatrixCursor(p ?: arrayOf("_id")).apply {
                    if (p?.size == 5) l.forEach { addRow(arrayOf<Any?>(it.soubor.path, it.nazev, it.velikost, it.pridano / 1000, it.mime)) }
                }
            override fun getType(u: android.net.Uri): String? = null
            override fun insert(u: android.net.Uri, v: android.content.ContentValues?): android.net.Uri? = null
            override fun delete(u: android.net.Uri, s: String?, a: Array<String>?) = 0
            override fun update(u: android.net.Uri, v: android.content.ContentValues?, s: String?, a: Array<String>?) = 0
        })
        ukaz(Obr.Media("Galerie", cz.sperlich.soubory.ui.MediaDruh.POSLEDNI)); cekej("6 polož"); snimek("20-galerie")
        c.onNodeWithText("Složky").performClick(); cekej("Fotoaparát"); cekej("WhatsApp – fotky")
        val ulozene = { File(c.activity.cacheDir, "nahledy").walkTopDown().filter { it.isFile && it.name != ".cesta" }.toList() }
        pockej { ulozene().size >= 6 }; c.mainClock.advanceTimeBy(500); snimek("21-slozky-galerie")
        c.onNodeWithText("Fotoaparát").performClick(); cekej("4 polož"); assertEquals(cam, (Nav.zasobnik.last() as Obr.Media).slozka)
        // Po přesunu do trezoru nesmí náhled zůstat, ostatní ano
        val pred = ulozene().size; val f = l[1].soubor
        Trezor.zdrojeZeSouboru(listOf(f)).single().smazat(); assertEquals(pred - 1, ulozene().size)
        Nahledy.zapomen(wa); assertEquals(pred - 3, ulozene().size)
        // Zamčená složka se uklidí i po spuštění
        File(cam, "_ZAMEK").mkdirs(); Nahledy.uklid(); assertEquals(0, ulozene().size)
        Nastaveni.alba = false
    }

    @Test fun zalohy() {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(c.activity)
        Zalohy.ulohy.toList().forEach { Zalohy.smaz(c.activity, it.id) }
        cz.sperlich.soubory.ui.posledniData = domu()
        ukaz(Obr.Zalohy); cekej("nikdy nic nemaže")
        c.onNodeWithContentDescription("Nová záloha").performClick(); cekej("Co zálohovat")
        val o = Nav.zasobnik.last() as Obr.ZalohaUprava
        c.runOnUiThread { o.nas = null; o.zdroj = File(d, "Dovolená 2026").path; o.rucniCil = true; o.cil = File(tmp.root, "SD/Zaloha").path }
        cekej("Uložit zálohu"); snimek("22-nova-zaloha")
        c.runOnUiThread { o.plan = Plan.RUCNE }
        c.onNodeWithText("Uložit zálohu").performScrollTo().performClick(); cekej("Ještě neproběhla")
        Zalohy.stav(c.activity, Zalohy.ulohy[0].id, true, "Nahráno: 12 položek (56 MB)"); cekej("56 MB"); snimek("23-zalohy")
        assertEquals("Dovolená 2026", Zalohy.ulohy.single().nazev); Zalohy.smaz(c.activity, Zalohy.ulohy[0].id)
    }

    @Test fun ulozeniSdilenehoSouboru() {
        Nastaveni.oblibene.toList().forEach { Nastaveni.prepniOblibene(it) }; Nastaveni.zapomenPosledni()
        Nastaveni.prepniOblibene(File(d, "Dokumenty"))
        cz.sperlich.soubory.ui.posledniData = domu()
        Schranka.nastav(listOf(Polozka.Uri(android.net.Uri.parse("content://cizi/1"), "Z chatu.pdf", 5)), false)
        ukaz(Obr.Ulozit); cekej("Kam uložit?"); cekej("Otevři složku a dej Uložit sem"); snimek("24-kam-ulozit")
        c.onNodeWithText("Dokumenty").performClick(); cekej("Uložit sem"); cekej("Ukládáš")
        // Zpět až na úvod: pořád je vidět, že soubor není uložený, a jde pokračovat
        c.runOnUiThread { Nav.zasobnik.clear(); Nav.zasobnik.add(Obr.Domu) }; cekej("Ještě neuloženo"); snimek("25-ceka-na-ulozeni")
        c.onNodeWithText("Vybrat místo").performClick(); cekej("Kam uložit?")
        c.onNodeWithText("Zrušit").performClick(); pockej { Nav.zasobnik.last() is Obr.Domu }
        pockej { c.onAllNodesWithText("Ještě neuloženo").fetchSemanticsNodes().isEmpty() }
        Nastaveni.prepniOblibene(File(d, "Dokumenty"))
    }

    @Test fun nasPanelyHledaniFotky() {
        val heslo = System.getenv("NAS_TEST_HESLO").orEmpty(); org.junit.Assume.assumeTrue(heslo.isNotEmpty())
        val p = Pripojeni("ui", "Malina", "127.0.0.1", 22, "nastest", heslo, ""); Nas.odpojit("ui")
        val dom = try { Nas.domov(c.activity, p) } catch (e: NeznamyServer) { Nas.potvrdit("ui", e.otisk); Nas.domov(c.activity, p) }
        val j = "pan-" + System.nanoTime(); Nas.novaSlozka(c.activity, p, dom, j); Nas.nahrat(c.activity, p, listOf(File(d, "Foto 2.jpg"), File(d, "Foto 10.jpg"), File(d, "Dovolená 2026")), "$dom/$j")
        PripojeniUloziste.proTest(listOf(p)); cz.sperlich.soubory.ui.posledniData = domu()
        val o = Obr.DvaPanely(Obr.Slozka(d, "Hlavní úložiště"), Obr.Nas(p).also { it.dir = "$dom/$j" }); ukaz(o); cekej("Vpravo: NAS › $j"); snimek("29-panel-nas")
        c.onNodeWithText("Poznámky.txt").performTouchInput { longClick() }; cekej("Vybrat další položky"); c.onNodeWithText("Vybrat další položky").performClick(); c.waitForIdle()
        c.onNodeWithText("Kopírovat").performClick(); pockej { "Poznámky.txt" in Nas.jmena(c.activity, p, "$dom/$j") }; pockej { Prenosy.seznam.isEmpty() }
        // Druhý panel se sám obnoví
        pockej { c.onAllNodesWithText("Poznámky.txt").fetchSemanticsNodes().size == 2 }
        // Průběh přenosu
        val t = Prenos("Kopíruji na NAS: Film.mkv").apply { podil = .43f; ceka = false }; c.runOnUiThread { Prenosy.seznam.add(t) }; cekej("43 %"); snimek("30-prenos"); c.runOnUiThread { Prenosy.seznam.clear() }
        // Hledání bez diakritiky
        val h = Obr.HledaniNas(p, "$dom/$j", j); c.runOnUiThread { Nav.domu(); Nav.jdi(h) }; cekej("Piš část názvu")
        c.onNode(hasSetTextAction()).performTextInput("dovolena"); cekej("Nalezeno: 1"); pockej { h.cele }; snimek("31-hledani-nas")
        // Listování fotkami
        c.runOnUiThread { Nav.domu(); Nav.jdi(Obr.Nas(p).also { it.dir = "$dom/$j" }) }; cekej("Foto 2.jpg")
        c.onNodeWithText("Foto 2.jpg").performClick(); cekej("1 / 2"); pockej { c.onAllNodes(androidx.compose.ui.test.hasContentDescription("Sdílet")).fetchSemanticsNodes().isNotEmpty() }
        c.onRoot().performTouchInput { down(androidx.compose.ui.geometry.Offset(width * .9f, height / 2f)); moveTo(androidx.compose.ui.geometry.Offset(width * .1f, height / 2f)); up() }; cekej("2 / 2")
        Nas.smazat(c.activity, p, listOf("$dom/$j" to true)); PripojeniUloziste.proTest(emptyList())
    }

    private fun zpet() { c.runOnUiThread { c.activity.onBackPressedDispatcher.onBackPressed() }; c.waitForIdle() }

    @Test fun navigaceZpet() {
        Nastaveni.zapomenPosledni()
        // Z oblíbených rovnou do hloubky: Zpět zavře, neleze po nadřazených
        val o = Obr.Slozka(d, "Hlavní úložiště", File(d, "Dokumenty")); ukaz(o); cekej("Smlouvy")
        c.onNodeWithText("Smlouvy").performClick(); cekej("Prázdná složka")
        c.onNodeWithContentDescription("Zpět").performClick(); c.waitForIdle(); assertEquals(File(d, "Dokumenty"), o.dir)
        c.onNodeWithText("Hlavní úložiště").performClick(); cekej("Faktura leden"); assertEquals(d, o.dir)
        zpet(); assertEquals(File(d, "Dokumenty"), o.dir); assertEquals(o, Nav.zasobnik.last())
        zpet(); assertTrue(Nav.zasobnik.last() is Obr.Domu)
        c.runOnUiThread { Nav.jdi(Obr.Slozka(d, "Hlavní úložiště", File(d, "Dokumenty"))) }; cekej("Smlouvy")
        c.onNodeWithContentDescription("Úvodní obrazovka").performClick(); c.waitForIdle(); assertEquals(1, Nav.zasobnik.size)
        val h = Historie<Int>(); h.odchod(1, 2); h.odchod(2, 3); h.odchod(3, 1); assertTrue(h.prazdna)
    }

    @Test fun vyberTahemAIkonou() {
        val o = Obr.Slozka(d, "Hlavní úložiště"); ukaz(o); cekej("Poznámky.txt")
        fun stred(t: String) = c.onNodeWithText(t).fetchSemanticsNode().boundsInRoot.center
        val a = stred("Dokumenty"); val z = stred("Foto 2.jpg")
        c.onRoot().performTouchInput { down(a); advanceEventTime(800); move(); moveTo(androidx.compose.ui.geometry.Offset(a.x, (a.y + z.y) / 2)); moveTo(z); up() }
        c.waitForIdle(); val n = o.vybrane.size; assertTrue("vybráno $n", n >= 3)
        assertTrue(File(d, "Dokumenty") in o.vybrane && File(d, "Foto 2.jpg") in o.vybrane)
        // Po tahu žádná nabídka přes obrazovku
        assertEquals(0, c.onAllNodesWithText("Vybrat další položky").fetchSemanticsNodes().size); snimek("26-vyber-tahem")
        c.onNodeWithContentDescription("Obrátit výběr").performClick(); c.waitForIdle(); assertFalse(File(d, "Dokumenty") in o.vybrane)
        zpet(); assertEquals(0, o.vybrane.size); assertEquals(o, Nav.zasobnik.last())
        // Klepnutí na ikonu vybere bez otevření
        val r = c.onNodeWithText("Dokumenty").fetchSemanticsNode().boundsInRoot
        c.onRoot().performTouchInput { click(androidx.compose.ui.geometry.Offset(r.left + 70f, r.center.y)) }; c.waitForIdle()
        assertEquals(listOf(File(d, "Dokumenty")), o.vybrane.toList()); assertEquals(d, o.dir)
        // Podržení jiné položky vybere úsek mezi nimi
        c.onNodeWithText("Foto 2.jpg").performTouchInput { longClick() }; c.waitForIdle(); assertEquals(n, o.vybrane.size)
        // Zmizelý soubor nezůstane vybraný
        File(d, "Foto 2.jpg").delete(); c.runOnUiThread { Zmeny.nahlas() }; pockej { o.vybrane.size == n - 1 }
    }

    @Test fun nasNavigace() {
        val heslo = System.getenv("NAS_TEST_HESLO").orEmpty(); org.junit.Assume.assumeTrue(heslo.isNotEmpty())
        val p = Pripojeni("ui", "Malina", "127.0.0.1", 22, "nastest", heslo, ""); Nas.odpojit("ui")
        val dom = try { Nas.domov(c.activity, p) } catch (e: NeznamyServer) { Nas.potvrdit("ui", e.otisk); Nas.domov(c.activity, p) }
        val j = "ui-" + System.nanoTime(); Nas.novaSlozka(c.activity, p, dom, j); Nas.novaSlozka(c.activity, p, "$dom/$j", "Filmy")
        val o = Obr.Nas(p).also { it.dir = "$dom/$j" }; ukaz(o); cekej("Filmy"); snimek("27-nas")
        // Celá cesta od kořene, nad výchozí složku se jde dostat
        c.onNodeWithText("home").performClick(); cekej("nastest"); assertEquals("/home", o.dir)
        zpet(); cekej("Filmy"); assertEquals("$dom/$j", o.dir)
        c.onNodeWithContentDescription("Disky na NAS").performClick(); cekej("Celý NAS"); c.onNodeWithText("Celý NAS (/)").performClick(); pockej { o.dir == "/" }; cekej("etc")
        zpet(); cekej("Filmy")
        // Ukládání: je vidět kam, dá se založit složka
        c.runOnUiThread { Schranka.nastav(listOf(Polozka.Lok(File(d, "Poznámky.txt"))), false) }; cekej("Do složky: $j (NAS)"); snimek("28-nas-vkladani")
        c.onNodeWithText("Filmy").performClick(); cekej("Do složky: Filmy (NAS)"); cekej("Prázdná složka")
        c.onNodeWithText("Vložit sem").performClick(); pockej { Nas.seznam(c.activity, p, "$dom/$j/Filmy").size == 1 }; pockej { Prenosy.seznam.isEmpty() }
        c.runOnUiThread { Schranka.nastav(listOf(Polozka.Lok(File(d, "Poznámky.txt"))), false) }; cekej("Jiné místo")
        c.onNodeWithText("Jiné místo").performClick(); cekej("Kam kopírovat?"); c.onNodeWithText("Zrušit").performClick(); pockej { Nav.zasobnik.last() === o }
        // Mazání jde do koše na NAS
        pockej { c.onAllNodesWithText("Poznámky.txt").fetchSemanticsNodes().size == 1 }
        c.onNodeWithText("Poznámky.txt").performTouchInput { longClick() }; cekej("Stáhnout do vybrané složky"); c.onNodeWithText("Vybrat další položky").performClick(); c.waitForIdle()
        c.onNodeWithText("Smazat").performClick(); cekej("Prázdná složka"); pockej { Nas.obsahKose(c.activity, p).any { it.jmeno == "Poznámky.txt" } }
        Nas.smazatZKose(c.activity, p, Nas.obsahKose(c.activity, p)); Nas.smazat(c.activity, p, listOf("$dom/$j" to true))
    }

    @Test fun podrzeniNabidneTrezor() {
        val o = Obr.Slozka(d, "Hlavní úložiště"); ukaz(o); cekej("Faktura leden")
        c.onNodeWithText("Poznámky.txt").performTouchInput { longClick() }; cekej("Přesunout do trezoru")
        snimek("19-podrzeni", org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView)
        c.onNodeWithText("Přesunout do trezoru").performClick(); c.waitForIdle()
        assertTrue(Nav.zasobnik.last() is Obr.Trezor); assertEquals(0, o.vybrane.size)
        assertEquals(listOf(File(d, "Poznámky.txt")), Trezor.cekajici)
        // Dokud není trezor odemčený, originál zůstává
        assertTrue(File(d, "Poznámky.txt").exists()); Trezor.cekajici = emptyList()
    }

    @Test fun mrizkaTmava() {
        Nastaveni.vzhled = Vzhled.TMAVY; Nastaveni.mrizka = true
        ukaz(Obr.Slozka(d, "Hlavní úložiště")); cekej("Faktura"); snimek("06-mrizka")
    }

    @Test fun hledani() {
        ukaz(Obr.Hledani(d, "Hlavní úložiště"))
        c.onNode(hasSetTextAction()).performTextInput("FAKTUR")
        cekej("Nalezeno: 2"); c.onNodeWithText("kopie faktury.pdf").assertIsDisplayed(); snimek("07-hledani")
    }

    @Test fun rozbor() {
        val o = Obr.Rozbor(d); ukaz(o); cekej("Dovolená 2026"); snimek("08-rozbor")
        c.onNodeWithText("Duplicity").performClick(); cekej("Vybrat kopie navíc")
        c.onNodeWithText("Vybrat kopie navíc").performClick(); c.waitForIdle()
        assertEquals(1, o.vybrane.size); snimek("09-duplicity")
    }

    @Test fun archiv() {
        ukaz(Obr.Archiv(File(d, "Archiv.zip"))); cekej("kopie faktury"); snimek("10-archiv")
        c.onNodeWithContentDescription("Rozbalit do složky").performClick()
        pockej { File(d, "Archiv/Poznámky.txt").exists() }
    }

    @Test fun editor() {
        ukaz(Obr.Editor(File(d, "Poznámky.txt"))); cekej("mléko")
        c.onNode(hasSetTextAction()).performTextInput("Pondělí\n"); cekej("Neuloženo"); snimek("11-editor")
        c.onNodeWithContentDescription("Uložit").performClick()
        pockej { File(d, "Poznámky.txt").readText().contains("Pondělí") }
    }

    @Test @Config(qualifiers = "cs-w891dp-h411dp-xhdpi") fun dvaPanely() {
        ukaz(Obr.DvaPanely(Obr.Slozka(d, "Hlavní úložiště"), Obr.Slozka(d, "Hlavní úložiště", File(d, "Dovolená 2026"))))
        cekej("kopie faktury"); snimek("12-dva-panely")
    }

    @Test fun dvaPanelyNaVysku() {
        ukaz(Obr.DvaPanely(Obr.Slozka(d, "Hlavní úložiště"), Obr.Slozka(d, "Hlavní úložiště", File(d, "Hudba"))))
        cekej("Vpravo: Hudba"); snimek("13-panely-na-vysku")
        // Kopie rovnou do druhého panelu, bez schránky
        c.onNodeWithText("Poznámky.txt").performTouchInput { longClick() }; cekej("Vybrat další položky"); c.onNodeWithText("Vybrat další položky").performClick(); c.waitForIdle()
        c.onNodeWithText("Kopírovat").performClick(); pockej { File(d, "Hudba/Poznámky.txt").exists() }; assertTrue(Schranka.polozky.isEmpty())
        pockej { Prenosy.seznam.isEmpty() }
    }

    @Test fun nastaveni() {
        ukaz(Obr.Moznosti); cekej("Barvy podle tapety"); cekej("Zkontrolovat aktualizaci"); snimek("14-nastaveni")
        c.onNodeWithText("Tmavý").performClick(); c.waitForIdle(); assertEquals(Vzhled.TMAVY, Nastaveni.vzhled)
    }

    @Test fun menuOblibeneAPosledni() {
        Nastaveni.zapomenPosledni(); Nastaveni.oblibene.toList().forEach { Nastaveni.prepniOblibene(it) }
        cz.sperlich.soubory.ui.posledniData = domu()
        PripojeniUloziste.seznam.size
        val o = Obr.Slozka(d, "Hlavní úložiště", File(d, "Dokumenty")); ukaz(o); cekej("Smlouvy")
        c.mainClock.advanceTimeBy(1500); pockej { Nastaveni.posledni.isNotEmpty() }
        c.onNodeWithText("Smlouvy").performClick(); cekej("Prázdná složka"); c.mainClock.advanceTimeBy(1500); pockej { Nastaveni.posledni.size == 2 }
        assertEquals(File(d, "Dokumenty/Smlouvy").path, Nastaveni.posledni[0])
        c.onNodeWithContentDescription("Přidat do oblíbených").performClick(); assertEquals(listOf(File(d, "Dokumenty/Smlouvy").path), Nastaveni.oblibene)
        Nastaveni.prepniOblibene(File(d, "Dovolená 2026")); Nastaveni.navstiveno("nas:neni:/srv/Filmy")
        c.runOnUiThread { cz.sperlich.soubory.ui.Menu.otevrit(0) }; cekej("SD karta"); snimek("16-menu")
        c.onNodeWithContentDescription("Oblíbené").performClick(); cekej("Dovolená 2026"); snimek("17-oblibene")
        c.onNodeWithContentDescription("Poslední cesty").performClick(); cekej("Vymazat"); cekej("Teď není dostupná"); snimek("18-posledni")
        c.onNodeWithContentDescription("Oblíbené").performClick(); cekej("Dovolená 2026")
        c.onNodeWithText("Dovolená 2026").performClick(); cekej("kopie faktury")
        assertEquals(File(d, "Dovolená 2026"), (Nav.zasobnik.last() as Obr.Slozka).dir)
        // Zavřené menu nesmí nic překrývat a tahem od kraje se zase otevře
        pockej { c.onAllNodesWithText("SD karta").fetchSemanticsNodes().isEmpty() }
        c.onRoot().performTouchInput { swipeRight(startX = 5f, endX = width * .7f) }; c.waitForIdle()
        assertTrue(cz.sperlich.soubory.ui.Menu.otevrene); c.runOnUiThread { cz.sperlich.soubory.ui.Menu.zavrit() }
    }

    @Test fun nasATrezor() {
        ukaz(Obr.NasSeznam); cekej("Zatím žádné připojení"); snimek("15-nas")
    }
}
