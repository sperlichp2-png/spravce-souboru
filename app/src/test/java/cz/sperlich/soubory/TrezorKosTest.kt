package cz.sperlich.soubory

import android.content.Context
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import android.util.Base64
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.StorageVolumeBuilder
import java.io.File
import java.io.IOException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrezorKosTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val ul: File get() = Environment.getExternalStorageDirectory()

    @Before fun priprav() {
        Prubeh.zruseno = false
        ul.mkdirs()
        val v = StorageVolumeBuilder("0", ul, "Telefon", Process.myUserHandle(), Environment.MEDIA_MOUNTED).setIsPrimary(true).build()
        shadowOf(ctx.getSystemService(StorageManager::class.java)).apply { resetStorageVolumeList(); addStorageVolume(v) }
    }

    private fun selze(blok: () -> Unit) { try { blok() } catch (e: IOException) { return }; throw AssertionError("mělo selhat") }

    /** Přesně tak, jak klíč ukládaly verze 1 až 4: jeden soubor a 150 000 kol. */
    private fun staryKlic(pin: String) {
        Trezor.zalozit(ctx, pin)
        val f = Trezor::class.java.getDeclaredField("klic").apply { isAccessible = true }
        val master = (f.get(Trezor) as javax.crypto.SecretKey).encoded
        val salt = Krypto.nahodne(16); val iv = Krypto.nahodne(12)
        val k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pin.toCharArray(), salt, 150_000, 256)).encoded
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(k, "AES"), GCMParameterSpec(128, iv)) }
        fun b(x: ByteArray) = Base64.encodeToString(x, Base64.NO_WRAP)
        File(Trezor.slozka, "klic.json").writeText(
            JSONObject().put("verze", 1).put("salt", b(salt)).put("iter", 150_000).put("iv", b(iv)).put("klic", b(c.doFinal(master))).toString()
        )
        File(Trezor.slozka, "klic-2.json").delete()
    }

    @Test fun stavajiciTrezorSeOtevreAZesili() {
        staryKlic("1234")
        val o = File(ul, "Tajné.txt").apply { writeText("obsah") }
        assertEquals(0, Trezor.pridat(Trezor.zdrojeZeSouboru(listOf(o)))); assertFalse(o.exists())
        Trezor.zamknout()
        assertFalse(Trezor.odemknoutPinem("9999")); assertTrue(Trezor.odemknoutPinem("1234"))
        assertEquals(600_000, JSONObject(File(Trezor.slozka, "klic.json").readText()).getInt("iter"))
        assertTrue(File(Trezor.slozka, "klic-2.json").exists())
        Trezor.zmenitPin("tri slova kun"); Trezor.zamknout()
        // Poškozený hlavní klíč i seznam: otevře se z kopií.
        File(Trezor.slozka, "klic.json").writeText("{")
        assertFalse(Trezor.odemknoutPinem("1234")); assertTrue(Trezor.odemknoutPinem("tri slova kun"))
        assertEquals(listOf("Tajné.txt"), Trezor.polozky.map { it.jmeno })
        assertEquals("obsah", Trezor.vratit(ctx, Trezor.polozky).single().readText()); assertTrue(o.exists())
        Trezor.zamknout()
    }

    @Test fun novyTrezorNeprepiseStary() {
        staryKlic("1234")
        Trezor.pridat(Trezor.zdrojeZeSouboru(listOf(File(ul, "a").apply { writeText("a") })))
        Trezor.zamknout()
        File(Trezor.slozka, "klic.json").delete()
        assertTrue(Trezor.existuje()); selze { Trezor.zalozit(ctx, "neco noveho kun") }; selze { Trezor.odemknoutPinem("1234") }
    }

    @Test fun hadaniKoduSeZpomali() {
        staryKlic("1234"); Trezor.zamknout()
        repeat(5) { assertFalse(Trezor.odemknoutPinem("000$it")) }
        assertTrue(Trezor.cekatSekund() in 25..30)
        assertFalse("během čekání neprojde ani správný kód", Trezor.odemknoutPinem("1234"))
        Trezor::class.java.getDeclaredField("cekatDo").apply { isAccessible = true; setLong(Trezor, 0) }
        assertTrue(Trezor.odemknoutPinem("1234")); Trezor.zamknout()
    }

    @Test fun kosAVraceni() {
        val f = File(ul, "A/b.txt").apply { parentFile!!.mkdirs(); writeText("x") }
        val z = Kos.vyhodit(ctx, listOf(f)); assertFalse(f.exists())
        Kos.obnovit(ctx, z); assertEquals("x", f.readText())
        // Ztracený seznam koše nesmí skrýt soubory
        Kos.vyhodit(ctx, listOf(f)); File(ul, ".Kos_Spravce/index.json").writeText("[{")
        assertEquals(1, Kos.seznam(ctx).size)
        selze { Kos.vyhodit(ctx, listOf(File("/tmp/mimo").apply { writeText("x") })) }; assertTrue(File("/tmp/mimo").exists())
        selze { Kos.vyhodit(ctx, listOf(ul)) }
    }

    @Test fun kopirovaniSeStejnymJmenem() {
        val z = File(ul, "Z/a.txt").apply { parentFile!!.mkdirs(); writeText("nový") }
        val cil = File(ul, "Cíl").apply { mkdirs() }; val c = File(cil, "a.txt").apply { writeText("starý") }
        Soubory.kopirovat(ctx, listOf(z), cil, false, Kolize.PRESKOCIT); assertEquals("starý", c.readText()); assertEquals(1, cil.list()!!.size)
        Soubory.kopirovat(ctx, listOf(z), cil, false, Kolize.OBA); assertEquals("nový", File(cil, "a (1).txt").readText()); assertEquals("starý", c.readText())
        Soubory.kopirovat(ctx, listOf(z), cil, true, Kolize.NAHRADIT); assertEquals("nový", c.readText()); assertFalse(z.exists())
        assertEquals("starý", Kos.seznam(ctx).first { it.jmeno == "a.txt" }.soubor.readText())
        selze { Soubory.kopirovat(ctx, listOf(cil), File(cil, "uvnitř").apply { mkdirs() }, true) }
    }
}
