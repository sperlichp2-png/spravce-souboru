package cz.sperlich.soubory

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Kde zamčená složka leží. */
sealed class Misto {
    abstract val nazev: String
    abstract val popis: String
    abstract fun sklad(ctx: Context): Sklad

    data class Lok(val f: File) : Misto() {
        override val nazev get() = f.name
        override val popis get() = "V telefonu"
        override fun sklad(ctx: Context): Sklad = LokalniSklad(f)
    }

    data class Vzd(val p: Pripojeni, val cesta: String) : Misto() {
        override val nazev get() = cesta.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }
        override val popis get() = "NAS ${p.nazev}"
        override fun sklad(ctx: Context): Sklad {
            val app = ctx.applicationContext
            return SftpSklad(cesta) { Nas.noveSpojeni(app, p) }
        }
    }
}

/** Právě odemčená složka. Vždy nejvýš jedna; při odchodu z aplikace se zamkne. */
object Zamky {
    var otevreny by mutableStateOf<Zamek?>(null)
        private set
    var misto: Misto? = null
        private set

    fun nastav(m: Misto, z: Zamek) {
        if (otevreny !== z) zamknout()
        misto = m
        otevreny = z
    }

    fun zamknout() {
        val z = otevreny
        otevreny = null
        misto = null
        // Běžící operace si spojení dokončí a zavře sama.
        if (z != null && !Prubeh.aktivni) zavri(z.sklad)
    }

    fun zavri(s: Sklad) { Thread { runCatching { s.zavri() } }.start() }

    private fun docasna(ctx: Context) = File(ctx.cacheDir, "zamek")

    /** Smaže dešifrované kopie otevřených souborů. */
    fun uklidit(ctx: Context) { docasna(ctx).deleteRecursively() }

    fun docasny(ctx: Context, z: Zamek, p: VZamku): File {
        val f = File(File(docasna(ctx), p.id).apply { mkdirs() }, p.jmeno)
        if (f.exists()) return f
        val tmp = File(f.parentFile, ".cast")
        var n = 0L
        try {
            tmp.outputStream().use { o -> z.desifrujDo(p, o) { n += it; Prubeh.krok(n, p.velikost) } }
            if (!tmp.renameTo(f)) throw IOException("Soubor nejde připravit")
        } finally {
            tmp.delete()
        }
        return f
    }

    fun stranka(ctx: Context): ByteArray = ctx.assets.open("odemknout.html").use { it.readBytes() }

    // Kopie klice.json v telefonu (zabalená kódem, sama nic neotevře) pro případ, že se soubor na NAS poškodí.

    private fun klicKopie(m: Misto) = "kopie." + when (m) {
        is Misto.Lok -> m.f.absolutePath
        is Misto.Vzd -> m.p.id + ":" + m.cesta
    }

    fun kopieKlice(ctx: Context, m: Misto): String? = prefs(ctx).getString(klicKopie(m), null)

    /** Ukládá se jen klíč ověřený podpisem, aby poškozený nebo podstrčený nepřepsal dobrou kopii. */
    fun ulozKopiiKlice(ctx: Context, m: Misto, z: Zamek) {
        runCatching { z.platnyKlic() }.getOrNull()?.let { prefs(ctx).edit().putString(klicKopie(m), it).apply() }
    }

    private val NEPOVOLENE = Regex("""[<>:"\\|?*\p{Cntrl}]""")

    /** Jméno použitelné na úložišti telefonu (z NAS může přijít i s ? nebo :). */
    fun bezpecneJmeno(cesta: String) = cesta.replace(NEPOVOLENE, "_")

    fun smazKopiiKlice(ctx: Context, m: Misto) { prefs(ctx).edit().remove(klicKopie(m)).apply() }

    // ---------- otisk prstu: hlavní klíč složky zašifrovaný klíčem z čipu, který uvolní jen otisk ----------

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("zamky", Context.MODE_PRIVATE)
    private fun keystore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun alias(id: String) = "zamek_$id"
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun zB64(s: String) = Base64.decode(s, Base64.NO_WRAP)

    fun otiskZapnuty(ctx: Context, id: String) = prefs(ctx).contains("$id.ct")

    fun otiskSifraZapnout(id: String): Cipher {
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(alias(id), KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                .setInvalidatedByBiometricEnrollment(true)
                .build()
        )
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, g.generateKey()) }
    }

    fun otiskUloz(ctx: Context, z: Zamek, c: Cipher) {
        val ct = c.doFinal(z.hlavniKlic)
        prefs(ctx).edit().putString("${z.id}.iv", b64(c.iv)).putString("${z.id}.ct", b64(ct)).apply()
    }

    fun otiskSifraOdemknout(ctx: Context, id: String): Cipher? {
        val iv = prefs(ctx).getString("$id.iv", null) ?: return null
        return try {
            val k = keystore().getKey(alias(id), null) as? SecretKey ?: return null
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, zB64(iv))) }
        } catch (e: KeyPermanentlyInvalidatedException) {
            otiskVypnout(ctx, id)
            null
        } catch (e: Exception) {
            null
        }
    }

    fun otiskKlic(ctx: Context, id: String, c: Cipher): ByteArray =
        c.doFinal(zB64(prefs(ctx).getString("$id.ct", null) ?: throw IOException("Otisk není nastavený")))

    fun otiskVypnout(ctx: Context, id: String) {
        prefs(ctx).edit().remove("$id.iv").remove("$id.ct").apply()
        runCatching { keystore().deleteEntry(alias(id)) }
    }
}
