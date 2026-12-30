package cz.sperlich.soubory

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ZalohaTest {
    @get:Rule val tmp = TemporaryFolder()
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private lateinit var z: File
    private lateinit var c: File

    @Before fun priprav() {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(ctx)
        Zalohy.zastavene.clear()
        z = tmp.newFolder("telefon"); c = File(tmp.root, "karta/Zaloha")
        File(z, "Camera").mkdirs(); File(z, "Android/data/x").mkdirs()
        File(z, "Camera/1.jpg").writeText("jedna"); File(z, "2.txt").writeText("dva"); File(z, "Android/data/x/tajne").writeText("x"); File(z, ".skryte").writeText("x")
    }

    private fun uloha(zdroj: File = z) = Uloha("u1", "Test", zdroj.path, null, c.path, Plan.RUCNE, 2, true, true, System.currentTimeMillis())
    private fun spust(obnovit: Boolean = false): ListenableWorker.Result = runBlocking {
        TestListenableWorkerBuilder<ZalohaWorker>(ctx).setInputData(workDataOf("id" to "u1", "rucne" to true, "obnovit" to obnovit)).build().doWork()
    }
    private fun obsah() = c.walkTopDown().filter { it.isFile }.map { it.relativeTo(c).path }.toSet()

    @Test fun celyBeh() {
        Zalohy.uloz(ctx, uloha())
        spust().let { assertEquals("${Zalohy.stavy["u1"]}", ListenableWorker.Result.success(), it) }
        assertEquals(setOf("Camera/1.jpg", "2.txt", CilZalohy.ZNACKA), obsah())
        assertTrue(Zalohy.stavy["u1"]!!.text, Zalohy.stavy["u1"]!!.ok); assertTrue(Zalohy.behy.isEmpty())
        spust(); assertEquals("Všechno už bylo zálohované", Zalohy.stavy["u1"]!!.text)
        // Změněný soubor stejné velikosti, starší verze zůstane
        File(z, "2.txt").apply { writeText("DVA"); setLastModified(System.currentTimeMillis() + 10_000) }
        spust(); assertEquals("DVA", File(c, "2.txt").readText())
        assertEquals("dva", File(c, CilZalohy.VERZE).walkTopDown().single { it.name == "2.txt" }.readText())
        // Smazané v telefonu v záloze zůstává a jde obnovit
        File(z, "Camera/1.jpg").delete(); spust(); assertTrue(File(c, "Camera/1.jpg").exists())
        spust(obnovit = true); assertEquals("jedna", File(z, "Camera/1.jpg").readText()); assertFalse(z.list()!!.any { it.startsWith(CilZalohy.CAST) })
        // Odpojená karta: cíl zmizí a záloha nesmí začít znovu do prázdna
        c.renameTo(File(tmp.root, "odpojeno")); spust()
        assertFalse(Zalohy.stavy["u1"]!!.ok); assertTrue(Zalohy.stavy["u1"]!!.text.contains("předchozí záloha")); assertFalse(c.exists())
        // Uložené úlohy přežijí restart
        Zalohy.init(ctx); assertEquals(1, Zalohy.ulohy.size)
        Zalohy.smaz(ctx, "u1"); assertTrue(File(tmp.root, "odpojeno/2.txt").exists())
    }

    @Test fun cestyAcas() {
        assertNotNull(Zalohy.kontrolaCest("/a/b", null, "/a/b/c")); assertNotNull(Zalohy.kontrolaCest("/a/b", null, "/a")); assertNotNull(Zalohy.kontrolaCest("/a", "n", "/"))
        // Plán se opravdu zařadí a smazáním úlohy zmizí
        val wm = androidx.work.WorkManager.getInstance(ctx)
        Zalohy.uloz(ctx, uloha().copy(plan = Plan.DENNE)); assertEquals(1, wm.getWorkInfosForUniqueWork("zaloha-u1").get().count { !it.state.isFinished })
        Zalohy.smaz(ctx, "u1"); assertEquals(0, wm.getWorkInfosForUniqueWork("zaloha-u1").get().count { !it.state.isFinished })
        assertNull(Zalohy.kontrolaCest("/a/b", null, "/a/bc")); assertNull(Zalohy.kontrolaCest("/a", "n", "/a"))
        assertEquals(60, Zalohy.prodleva(LocalDateTime.of(2026, 1, 1, 1, 0), 2).toMinutes()); assertEquals(24 * 60, Zalohy.prodleva(LocalDateTime.of(2026, 1, 1, 2, 0), 2).toMinutes())
    }

    @Test fun poradiTrezoru() {
        listOf("index.bin", "index.zal", "klic.json", "data/a.bin").forEach { File(z, it).apply { parentFile!!.mkdirs(); writeText("x") } }
        val poradi = ArrayList<String>()
        Zalohovani(z, LokalniCil(c), {}) { t, _, _ -> t.substringAfter(": ", "").let { if (it.isNotEmpty() && it !in poradi) poradi += it } }.zalohuj("x", false)
        assertEquals("klic.json", poradi.first()); assertEquals(setOf("index.bin", "index.zal"), poradi.takeLast(2).toSet())
    }
}
