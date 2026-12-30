package cz.sperlich.soubory

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/** Aktualizace z vydání na GitHubu. Ozve se tam, jen když si o to uživatel řekne tlačítkem. */
object Aktualizace {
    private const val ADRESA = "https://api.github.com/repos/sperlichp2-png/spravce-souboru/releases/latest"
    private const val VYDANI = "https://github.com/sperlichp2-png/spravce-souboru/releases/download/"
    private const val SOUBOR = "SpravceSouboru.apk"
    private const val NEJVIC = 300_000_000L

    class Verze(val cislo: Long, val adresa: String, val velikost: Long, val otisk: String, val novinky: String)

    fun mojeCislo(ctx: Context): Long = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode

    /** Nejnovější vydaná verze, i když je stejná jako nainstalovaná. */
    fun zjisti(): Verze = try {
        val c = otevri(ADRESA)
        try {
            when (val k = c.responseCode) {
                200 -> precti(c.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8))
                403, 429 -> throw ChybaProCloveka("GitHub teď odmítá další dotazy, zkus to za hodinu")
                else -> throw ChybaProCloveka("GitHub odpověděl chybou $k, zkus to později")
            }
        } finally {
            c.disconnect()
        }
    } catch (e: IOException) {
        throw srozumitelne(e)
    }

    fun precti(text: String): Verze {
        val o = JSONObject(text)
        val cislo = o.getString("tag_name").removePrefix("v").toLongOrNull() ?: throw ChybaProCloveka("Vydání na GitHubu má nečekané označení")
        val a = o.getJSONArray("assets").let { l -> (0 until l.length()).map { l.getJSONObject(it) } }.firstOrNull { it.getString("name") == SOUBOR }
            ?: throw ChybaProCloveka("Ve vydání chybí instalační soubor")
        val adresa = a.getString("browser_download_url")
        val otisk = a.optString("digest").removePrefix("sha256:").lowercase()
        if (!adresa.startsWith(VYDANI) || otisk.length != 64) throw ChybaProCloveka("Vydání na GitHubu nevypadá v pořádku, nic se nestáhlo")
        // Poznámky k vydání obsahují i starší verze, zajímá nás jen první oddíl.
        val novinky = o.optString("body").replace("\r", "").trim().split(Regex("\n(?=## )")).first().lines()
            .joinToString("\n") { it.removePrefix("## ").replace(Regex("^[-*] "), "• ") }.trim().take(1500)
        return Verze(cislo, adresa, a.getLong("size"), otisk, novinky)
    }

    /** Stáhne a ověří instalační soubor. Vrátí ho, jen když je celý, novější a podepsaný stejným klíčem jako tahle aplikace. */
    fun stahni(ctx: Context, v: Verze): File {
        val dir = File(ctx.cacheDir, "aktualizace").apply { deleteRecursively(); mkdirs() }
        val f = File(dir, SOUBOR)
        try {
            stahniSoubor(v, f)
            zkontroluj(ctx, v, f)
            return f
        } catch (e: Exception) {
            f.delete()
            throw if (e is IOException) srozumitelne(e) else e
        }
    }

    internal fun stahniSoubor(v: Verze, f: File) {
        if (v.velikost !in 1..NEJVIC) throw ChybaProCloveka("Instalační soubor má nečekanou velikost")
        if (f.absoluteFile.parentFile!!.usableSpace < v.velikost * 3) throw ChybaProCloveka("Na aktualizaci není v telefonu dost místa")
        val c = otevri(v.adresa)
        try {
            if (c.responseCode != 200) throw ChybaProCloveka("Stažení se nepovedlo (chyba ${c.responseCode})")
            val md = MessageDigest.getInstance("SHA-256")
            var hotovo = 0L
            c.inputStream.use { vstup ->
                f.outputStream().use { ven ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = vstup.read(buf)
                        if (n < 0) break
                        hotovo += n
                        if (hotovo > v.velikost) break
                        ven.write(buf, 0, n)
                        md.update(buf, 0, n)
                        Prubeh.krok(hotovo, v.velikost)
                    }
                }
            }
            if (hotovo != v.velikost || md.digest().joinToString("") { "%02x".format(it) } != v.otisk) throw ChybaProCloveka("Soubor se nestáhl celý, zkus to znovu")
        } finally {
            c.disconnect()
        }
    }

    private fun zkontroluj(ctx: Context, v: Verze, f: File) {
        val pm = ctx.packageManager
        val nova = pm.getPackageArchiveInfo(f.path, PackageManager.GET_SIGNING_CERTIFICATES) ?: throw ChybaProCloveka("Stažený soubor není platná aplikace")
        val moje = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        if (nova.packageName != ctx.packageName || nova.longVersionCode != v.cislo) throw ChybaProCloveka("Stažený soubor je jiná aplikace, instalace se nespustila")
        if (nova.longVersionCode <= moje.longVersionCode) throw ChybaProCloveka("Tuhle nebo novější verzi už máš")
        val p = podpisy(nova)
        if (p.isEmpty() || p != podpisy(moje)) throw ChybaProCloveka("Nová verze není podepsaná stejným klíčem, instalace se nespustila")
    }

    private fun podpisy(i: PackageInfo): Set<String> = i.signingInfo?.apkContentsSigners.orEmpty().map { s ->
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    }.toSet()

    /** Předá soubor systémové instalaci, tu potvrzuje uživatel. */
    fun instaluj(ctx: Context, f: File) {
        try {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW).setDataAndType(uriPro(ctx, f), "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (e: ActivityNotFoundException) {
            zprava(ctx, "Telefon neumí spustit instalaci")
        }
    }

    private fun otevri(adresa: String) = (URL(adresa).openConnection() as HttpsURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        setRequestProperty("User-Agent", "SpravceSouboru")
        useCaches = false
    }

    // Obecné hlášky v chybaText mluví o NAS, tady by mátly.
    private fun srozumitelne(e: IOException): IOException = when {
        e is java.net.UnknownHostException || e is java.net.ConnectException || e is java.net.SocketException -> ChybaProCloveka("GitHub není dostupný, zkontroluj internet")
        e is java.net.SocketTimeoutException -> ChybaProCloveka("GitHub neodpovídá, zkus to znovu")
        else -> e
    }
}
