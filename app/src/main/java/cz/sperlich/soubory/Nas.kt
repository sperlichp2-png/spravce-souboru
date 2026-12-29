package cz.sperlich.soubory

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.SftpProgressMonitor
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Pripojeni(
    val id: String, val nazev: String, val host: String, val port: Int,
    val uzivatel: String, val heslo: String, val slozka: String
)

data class VzdSoubor(val jmeno: String, val cesta: String, val slozka: Boolean, val velikost: Long, val zmeneno: Long)

/** Šifrování hesel klíčem uloženým v čipu telefonu (Android Keystore). */
object Klicenka {
    private const val ALIAS = "hesla_nas"

    private fun klic(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return g.generateKey()
    }

    fun zasifruj(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, klic())
        return Base64.encodeToString(c.iv + c.doFinal(s.toByteArray()), Base64.NO_WRAP)
    }

    fun desifruj(s: String): String {
        val b = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, klic(), GCMParameterSpec(128, b, 0, 12))
        return String(c.doFinal(b, 12, b.size - 12))
    }
}

object PripojeniUloziste {
    var seznam by mutableStateOf<List<Pripojeni>>(emptyList())
        private set

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("nas", Context.MODE_PRIVATE)

    fun nacti(ctx: Context) {
        val a = runCatching { JSONArray(prefs(ctx).getString("seznam", "[]")) }.getOrDefault(JSONArray())
        seznam = (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Pripojeni(
                o.getString("id"), o.getString("nazev"), o.getString("host"), o.getInt("port"),
                o.getString("uzivatel"),
                runCatching { Klicenka.desifruj(o.getString("heslo")) }.getOrDefault(""),
                o.optString("slozka")
            )
        }
    }

    private fun uloz(ctx: Context, s: List<Pripojeni>) {
        val a = JSONArray()
        s.forEach {
            a.put(
                JSONObject().put("id", it.id).put("nazev", it.nazev).put("host", it.host).put("port", it.port)
                    .put("uzivatel", it.uzivatel).put("heslo", Klicenka.zasifruj(it.heslo)).put("slozka", it.slozka)
            )
        }
        prefs(ctx).edit().putString("seznam", a.toString()).apply()
        seznam = s
    }

    fun ulozit(ctx: Context, p: Pripojeni) {
        Nas.odpojit(p.id)
        uloz(ctx, if (seznam.any { it.id == p.id }) seznam.map { if (it.id == p.id) p else it } else seznam + p)
    }

    fun odebrat(ctx: Context, id: String) {
        Nas.odpojit(id)
        uloz(ctx, seznam.filter { it.id != id })
    }

    fun najdi(id: String) = seznam.firstOrNull { it.id == id }
}

/** První připojení: klíč serveru ještě neznáme a uživatel ho musí potvrdit. */
class NeznamyServer(val adresa: String, val otisk: String) :
    IOException("Server $adresa ještě neznám. Otevři ho nejdřív v seznamu NAS a potvrď jeho otisk.")

/** SFTP klient (Raspberry Pi s OpenMediaVault). */
object Nas {
    private val kanaly = HashMap<String, ChannelSftp>()

    /** Otisky, které uživatel právě potvrdil (připojení -> otisk). */
    private val potvrzene = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun potvrdit(id: String, otisk: String) { potvrzene[id] = otisk }

    private class Info(val heslo: String, val znamy: Boolean, val potvrzeny: String?) : UserInfo, UIKeyboardInteractive {
        var neznamy: String? = null
        override fun getPassphrase(): String? = null
        override fun getPassword(): String = heslo
        override fun promptPassword(message: String?): Boolean = true
        override fun promptPassphrase(message: String?): Boolean = false
        // Nový server projde jen s otiskem, který uživatel viděl a potvrdil; změněný klíč odmítneme.
        // Známý server, který najednou přijde s jiným typem klíče, hlásí knihovna jako nový – odmítnout.
        override fun promptYesNo(message: String?): Boolean {
            if (znamy || message == null || message.contains("CHANGED")) return false
            val otisk = Regex("""fingerprint is (\S+)""").find(message)?.groupValues?.get(1)?.trimEnd('.') ?: return false
            if (otisk == potvrzeny) return true
            neznamy = otisk
            return false
        }
        override fun showMessage(message: String?) {}
        override fun promptKeyboardInteractive(
            destination: String?, name: String?, instruction: String?,
            prompt: Array<out String>?, echo: BooleanArray?
        ): Array<String> = Array(prompt?.size ?: 0) { heslo }
    }

    private class Monitor(val pricti: (Long) -> Unit) : SftpProgressMonitor {
        override fun init(op: Int, src: String?, dest: String?, max: Long) {}
        override fun count(count: Long): Boolean {
            pricti(count)
            return !Prubeh.zruseno
        }
        override fun end() {}
    }

    private fun knownHosts(ctx: Context) = File(ctx.filesDir, "known_hosts")

    fun zapomenoutKlice(ctx: Context) {
        synchronized(this) {
            kanaly.keys.toList().forEach { odpojit(it) }
            knownHosts(ctx).delete()
        }
    }

    private fun kanal(ctx: Context, p: Pripojeni): ChannelSftp {
        kanaly[p.id]?.let { if (it.isConnected && it.session.isConnected) return it }
        odpojit(p.id)
        return noveSpojeni(ctx, p).also { kanaly[p.id] = it }
    }

    /** Samostatné spojení, o které se stará volající. */
    @Synchronized
    fun noveSpojeni(ctx: Context, p: Pripojeni): ChannelSftp {
        val kh = knownHosts(ctx)
        if (!kh.exists()) kh.createNewFile()
        val j = JSch()
        j.setKnownHosts(kh.absolutePath)
        val s = j.getSession(p.uzivatel, p.host, p.port)
        s.setPassword(p.heslo.toByteArray())
        val adresa = if (p.port == 22) p.host else "[${p.host}]:${p.port}"
        val znamy = j.hostKeyRepository.getHostKey(adresa, null)?.isNotEmpty() == true
        val info = Info(p.heslo, znamy, potvrzene[p.id])
        s.userInfo = info
        s.setConfig("StrictHostKeyChecking", "ask")
        s.setConfig("PreferredAuthentications", "password,keyboard-interactive")
        // Špatné heslo nezkoušet pořád dokola, server by mohl telefon zablokovat.
        s.setConfig("MaxAuthTries", "2")
        s.setServerAliveInterval(20000)
        try {
            s.connect(15000)
        } catch (e: JSchException) {
            info.neznamy?.let { throw NeznamyServer(adresa, it) }
            throw e
        }
        potvrzene.remove(p.id)
        val ch = s.openChannel("sftp") as ChannelSftp
        ch.connect(15000)
        return ch
    }

    fun odpojit(id: String) {
        synchronized(this) {
            kanaly.remove(id)?.let { ch ->
                runCatching { ch.disconnect() }
                runCatching { ch.session.disconnect() }
            }
        }
    }

    private fun <T> s(ctx: Context, p: Pripojeni, blok: (ChannelSftp) -> T): T = synchronized(this) {
        val ch = kanal(ctx, p)
        try {
            blok(ch)
        } catch (e: Zruseno) {
            throw e
        } catch (e: NeznamyServer) {
            throw e
        } catch (e: Exception) {
            val spojeno = runCatching { ch.isConnected && ch.session.isConnected }.getOrDefault(false)
            if (spojeno) throw e
            odpojit(p.id)
            blok(kanal(ctx, p))
        }
    }

    fun spoj(a: String, b: String) = if (a.endsWith("/")) a + b else "$a/$b"
    fun rodic(c: String): String = c.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" }

    fun domov(ctx: Context, p: Pripojeni): String =
        s(ctx, p) { ch -> if (p.slozka.isNotBlank()) p.slozka.trim() else ch.pwd() }

    private fun u(c: String) = sftpUvod(c)

    /** Odkaz (symlink) na složku se nesmí procházet: mazání by vyprázdnilo složku, na kterou ukazuje. */
    private fun jeOdkaz(ch: ChannelSftp, c: String) = ch.lstat(u(c)).isLink

    private fun jeSlozka(ch: ChannelSftp, c: String, e: ChannelSftp.LsEntry): Boolean {
        if (e.attrs.isLink && runCatching { ch.stat(u(c)).isDir }.getOrDefault(false)) {
            throw IOException("„${e.filename}“ je odkaz na jinou složku, ten kopírovat neumím")
        }
        return e.attrs.isDir
    }

    private fun polozky(ch: ChannelSftp, cesta: String): List<ChannelSftp.LsEntry> {
        val out = ArrayList<ChannelSftp.LsEntry>()
        for (o in ch.ls(u(cesta))) {
            val e = o as ChannelSftp.LsEntry
            if (e.filename == "." || e.filename == "..") continue
            if (!sftpJmenoOk(e.filename)) throw IOException("Server poslal neplatné jméno souboru")
            out += e
        }
        return out
    }

    fun seznam(ctx: Context, p: Pripojeni, cesta: String): List<VzdSoubor> = s(ctx, p) { ch ->
        polozky(ch, cesta)
            .filter { Nastaveni.skryte || !it.filename.startsWith(".") }
            .map { e ->
                val c = spoj(cesta, e.filename)
                var dir = e.attrs.isDir
                if (e.attrs.isLink) dir = runCatching { ch.stat(u(c)).isDir }.getOrDefault(false)
                VzdSoubor(e.filename, c, dir, e.attrs.size, e.attrs.mTime * 1000L)
            }
            .let { l ->
                when (Nastaveni.razeni) {
                    Razeni.NAZEV -> l.sortedWith(compareBy<VzdSoubor> { !it.slozka }.thenBy(PRIROZENE) { it.jmeno })
                    Razeni.DATUM -> l.sortedWith(compareBy<VzdSoubor> { !it.slozka }.thenByDescending { it.zmeneno })
                    Razeni.VELIKOST -> l.sortedWith(compareBy<VzdSoubor> { !it.slozka }.thenByDescending { it.velikost })
                }
            }
    }

    private fun velikostVzd(ch: ChannelSftp, cesta: String, slozka: Boolean): Long =
        if (!slozka) runCatching { ch.stat(u(cesta)).size }.getOrDefault(0L)
        else polozky(ch, cesta).sumOf { velikostVzd(ch, spoj(cesta, it.filename), it.attrs.isDir) }

    fun stahnout(ctx: Context, p: Pripojeni, zdroje: List<Pair<String, Boolean>>, cil: File): List<File> = s(ctx, p) { ch ->
        val celkem = zdroje.sumOf { velikostVzd(ch, it.first, it.second) }.coerceAtLeast(1)
        var hotovo = 0L
        val vysledky = ArrayList<File>()
        for ((c, dir) in zdroje) {
            val l = Soubory.volneJmeno(cil, Zamky.bezpecneJmeno(c.trimEnd('/').substringAfterLast('/')))
            try {
                stahniStrom(ch, c, dir, l) { hotovo += it; Prubeh.krok(hotovo, celkem) }
            } catch (e: Exception) {
                l.deleteRecursively(); throw e
            }
            vysledky += l
        }
        vysledky
    }

    private fun stahniStrom(ch: ChannelSftp, c: String, dir: Boolean, l: File, pricti: (Long) -> Unit) {
        if (dir) {
            if (!l.isDirectory && !l.mkdirs()) throw IOException("Nelze vytvořit složku ${l.name}")
            for (e in polozky(ch, c)) {
                val d = spoj(c, e.filename)
                stahniStrom(ch, d, jeSlozka(ch, d, e), Soubory.volneJmeno(l, Zamky.bezpecneJmeno(e.filename)), pricti)
            }
        } else {
            val at = ch.stat(u(c))
            val delka = at.size
            java.io.FileOutputStream(l).use { out -> ch.get(u(c), out, Monitor(pricti)); out.fd.sync() }
            if (Prubeh.zruseno) throw Zruseno()
            // Po přesunu se zdroj na NAS maže, kopie proto musí být celá.
            if (l.length() != delka) throw IOException("${l.name} se nestáhl celý")
            l.setLastModified(at.mTime * 1000L)
        }
    }

    /** Stáhne soubor do mezipaměti, aby šel otevřít. */
    fun stahnoutDocasne(ctx: Context, p: Pripojeni, cesta: String): File = s(ctx, p) { ch ->
        val celkem = runCatching { ch.stat(u(cesta)).size }.getOrDefault(0L)
        val d = File(ctx.cacheDir, "nas").apply { mkdirs() }
        val f = File(d, Zamky.bezpecneJmeno(cesta.substringAfterLast('/')))
        var hotovo = 0L
        try {
            f.outputStream().use { out -> ch.get(u(cesta), out, Monitor { hotovo += it; Prubeh.krok(hotovo, celkem) }) }
            if (Prubeh.zruseno) throw Zruseno()
        } catch (e: Exception) {
            f.delete(); throw e
        }
        f
    }

    private fun existuje(ch: ChannelSftp, c: String) = try {
        ch.lstat(u(c)); true
    } catch (e: com.jcraft.jsch.SftpException) {
        if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) false else throw e
    }

    private fun volneVzd(ch: ChannelSftp, dir: String, jmeno: String): String {
        var c = spoj(dir, jmeno)
        if (!existuje(ch, c)) return c
        val tecka = jmeno.lastIndexOf('.')
        val zaklad = if (tecka > 0) jmeno.substring(0, tecka) else jmeno
        val pripona = if (tecka > 0) jmeno.substring(tecka) else ""
        var i = 1
        while (true) {
            c = spoj(dir, "$zaklad ($i)$pripona")
            if (!existuje(ch, c)) return c
            i++
        }
    }

    fun nahrat(ctx: Context, p: Pripojeni, soubory: List<File>, cilCesta: String) = s(ctx, p) { ch ->
        val celkem = soubory.sumOf { Soubory.velikostStromu(it) }.coerceAtLeast(1)
        var hotovo = 0L
        for (f in soubory) {
            nahrajStrom(ch, f, volneVzd(ch, cilCesta, f.name)) { hotovo += it; Prubeh.krok(hotovo, celkem) }
        }
    }

    private fun nahrajStrom(ch: ChannelSftp, f: File, c: String, pricti: (Long) -> Unit) {
        if (f.isDirectory) {
            ch.mkdir(c)
            (f.listFiles() ?: throw IOException("Složku ${f.name} nejde přečíst")).forEach { nahrajStrom(ch, it, spoj(c, it.name), pricti) }
        } else {
            f.inputStream().use { ch.put(it, u(c), Monitor(pricti), ChannelSftp.OVERWRITE) }
            if (Prubeh.zruseno) {
                runCatching { ch.rm(u(c)) }
                throw Zruseno()
            }
            if (ch.stat(u(c)).size != f.length()) throw IOException("${f.name} se nenahrál celý")
            runCatching { ch.setMtime(u(c), (f.lastModified() / 1000).toInt()) }
        }
    }

    fun smazat(ctx: Context, p: Pripojeni, zdroje: List<Pair<String, Boolean>>) = s(ctx, p) { ch ->
        zdroje.forEach { (c, dir) -> smazStrom(ch, c, dir) }
    }

    private fun smazStrom(ch: ChannelSftp, c: String, dir: Boolean) {
        if (dir && !jeOdkaz(ch, c)) {
            for (e in polozky(ch, c)) smazStrom(ch, spoj(c, e.filename), e.attrs.isDir)
            ch.rmdir(u(c))
        } else ch.rm(u(c))
    }

    fun prejmenovat(ctx: Context, p: Pripojeni, stara: String, noveJmeno: String) = s(ctx, p) { ch ->
        val nova = spoj(rodic(stara), noveJmeno)
        // Některé servery by existující soubor tiše přepsaly.
        if (existuje(ch, nova)) throw IOException("„$noveJmeno“ už existuje")
        ch.rename(u(stara), u(nova))
    }

    fun novaSlozka(ctx: Context, p: Pripojeni, dir: String, jmeno: String) = s(ctx, p) { ch ->
        ch.mkdir(spoj(dir, jmeno))
    }

    fun presunout(ctx: Context, p: Pripojeni, cesty: List<String>, cil: String) = s(ctx, p) { ch ->
        cesty.forEach { c ->
            if (rodic(c) != cil.trimEnd('/').ifEmpty { "/" }) ch.rename(u(c), u(volneVzd(ch, cil, c.trimEnd('/').substringAfterLast('/'))))
        }
    }

    /** Volné a celkové místo na disku se složkou, když to server umí říct. */
    fun misto(ctx: Context, p: Pripojeni, cesta: String): Pair<Long, Long>? = s(ctx, p) { ch ->
        runCatching { ch.statVFS(u(cesta)).let { it.availForNonRoot * 1024 to it.size * 1024 } }.getOrNull()
    }

    private fun zavrit(ch: ChannelSftp?) {
        if (ch == null) return
        runCatching { ch.disconnect() }
        runCatching { ch.session.disconnect() }
    }

    /** Kopie v rámci NAS nebo mezi dvěma NAS. Data tečou přes telefon, na disk telefonu se neukládají. */
    fun kopirovatVzdalene(
        ctx: Context, zP: Pripojeni, zdroje: List<Pair<String, Boolean>>, cP: Pripojeni, cil: String, presun: Boolean
    ) {
        var z: ChannelSftp? = null
        var c: ChannelSftp? = null
        try {
            z = noveSpojeni(ctx, zP)
            c = noveSpojeni(ctx, cP)
            val zc = z
            val cc = c
            val celkem = zdroje.sumOf { velikostVzd(zc, it.first, it.second) }.coerceAtLeast(1)
            var hotovo = 0L
            val buf = ByteArray(128 * 1024)
            fun strom(zdroj: String, dir: Boolean, kam: String) {
                if (dir) {
                    cc.mkdir(kam)
                    for (e in polozky(zc, zdroj)) {
                        val d = spoj(zdroj, e.filename)
                        strom(d, jeSlozka(zc, d, e), spoj(kam, e.filename))
                    }
                    return
                }
                val at = zc.stat(u(zdroj))
                var n = 0L
                zc.get(u(zdroj)).use { i ->
                    cc.put(u(kam), ChannelSftp.OVERWRITE).use { o ->
                        while (true) {
                            val r = i.read(buf)
                            if (r < 0) break
                            o.write(buf, 0, r)
                            n += r; hotovo += r
                            Prubeh.krok(hotovo, celkem)
                        }
                    }
                }
                if (n != at.size || cc.stat(u(kam)).size != n) throw IOException("${zdroj.substringAfterLast('/')} se nezkopíroval celý")
                runCatching { cc.setMtime(u(kam), at.mTime) }
            }
            for ((cesta, dir) in zdroje) {
                val zd = cesta.trimEnd('/')
                if (zP.id == cP.id && (cil == zd || cil.startsWith("$zd/"))) throw IOException("Složku nejde kopírovat do sebe sama")
                if (dir && jeOdkaz(zc, zd)) throw IOException("„${zd.substringAfterLast('/')}“ je odkaz na jinou složku, ten kopírovat neumím")
                val kam = volneVzd(cc, cil, zd.substringAfterLast('/'))
                try {
                    strom(zd, dir, kam)
                } catch (e: Exception) {
                    runCatching { if (existuje(cc, kam)) smazStrom(cc, kam, dir) }
                    throw e
                }
                if (presun) smazStrom(zc, zd, dir)
            }
        } finally {
            zavrit(z)
            zavrit(c)
        }
    }
}
