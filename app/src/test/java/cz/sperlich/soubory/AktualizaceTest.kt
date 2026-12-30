package cz.sperlich.soubory

import org.junit.Assert.*
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AktualizaceTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun json(adresa: String = "https://github.com/sperlichp2-png/spravce-souboru/releases/download/v40/SpravceSouboru.apk", otisk: String = "sha256:" + "a".repeat(64)) =
        """{"tag_name":"v40","body":"## Nové\n- Jedna\n- Dvě\n\n## Starší\n- Tři","assets":[{"name":"SpravceSouboru.apk.sha256","size":85,"digest":"","browser_download_url":"x"},{"name":"SpravceSouboru.apk","size":123,"digest":"$otisk","browser_download_url":"$adresa"}]}"""

    private fun selze(blok: () -> Unit): String = try { blok(); throw AssertionError("mělo selhat") } catch (e: IOException) { e.message!! }

    @Test fun cteVydani() {
        val v = Aktualizace.precti(json())
        assertEquals(40L, v.cislo); assertEquals(123L, v.velikost); assertEquals("Nové\n• Jedna\n• Dvě", v.novinky)
        selze { Aktualizace.precti(json(adresa = "https://zly.example/SpravceSouboru.apk")) }
        selze { Aktualizace.precti(json(otisk = "")) }
    }

    @Test fun skutecneVydani() {
        val v = try { Aktualizace.zjisti() } catch (e: IOException) { println("GitHub: ${e.message}"); assumeNoException(e); return }
        assertTrue(v.cislo >= 32)
        val f = File(tmp.root, "a.apk")
        Prubeh.zruseno = false
        Aktualizace.stahniSoubor(v, f); assertEquals(v.velikost, f.length())
        println("STAZENO verze ${v.cislo}, ${f.length()} B")
        // Změněný otisk = soubor se nesmí použít
        assertTrue(selze { Aktualizace.stahniSoubor(Aktualizace.Verze(v.cislo, v.adresa, v.velikost, "0".repeat(64), ""), f) }.contains("nestáhl celý"))
    }
}
