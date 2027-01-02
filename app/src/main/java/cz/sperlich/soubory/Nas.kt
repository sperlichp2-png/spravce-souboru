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
        val stara = runCatching {
            JSONArray(prefs(ctx).getString("seznam", "[]")).let { a -> (0 until a.length()).associate { a.getJSONObject(it).let { o -> o.getString("id") to o.optString("heslo") } } }
        }.getOrDefault(emptyMap())
        val a = JSONArray()
        s.forEach {
            a.put(
                JSONObject().put("id", it.id).put("nazev", it.nazev).put("host", it.host).put("port", it.port)
                    // Heslo, které teď nejde rozšifrovat, se nepřepíše prázdným.
                    .put("uzivatel", it.uzivatel).put("heslo", if (it.heslo.isEmpty()) stara[it.id] ?: "" else Klicenka.zasifruj(it.heslo)).put("slozka", it.slozka)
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

    /** Bez ukládání; Android Keystore v testech není. */
    @androidx.annotation.VisibleForTesting internal fun proTest(l: List<Pripojeni>) { seznam = l }
}

/** První připojení: klíč serveru ještě neznáme a uživatel ho musí potvrdit. */
class NeznamyServer(val adresa: String, val otisk: String) :
    IOException("Server $adresa ještě neznám. Otevři ho nejdřív v seznamu NAS a potvrď jeho otisk.")

/** SFTP klient (Raspberry Pi s OpenMediaVault). */
object Nas {
    private class Spojeni(val ch: ChannelSftp, @Volatile var naposledy: Long)

    private val kanaly = java.util.concurrent.ConcurrentHashMap<String, Spojeni>()
    private val zamky = java.util.concurrent.ConcurrentHashMap<String, Any>()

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
        odpojitVse()
        knownHosts(ctx).delete()
    }

    // Přenos na pozadí a náhledy mají vlastní spojení, aby procházení složek nečekalo, až doběhnou.
    private const val PRENOS = "#prenos"
    private const val FOTO = "#foto"
    private val navic = ThreadLocal<String?>()
    private fun klic(p: Pripojeni) = p.id + if (Prubeh.vlakno.get() != null) PRENOS else navic.get().orEmpty()
    private fun <T> foto(blok: () -> T): T { navic.set(FOTO); try { return blok() } finally { navic.remove() } }
    fun odpojitPrenosy() = kanaly.keys.toList().filter { it.endsWith(PRENOS) }.forEach { odpojit(it) }

    private fun kanal(ctx: Context, p: Pripojeni): ChannelSftp {
        kanaly[klic(p)]?.let { x ->
            val ted = android.os.SystemClock.elapsedRealtime()
            // Po delší pauze (zhasnutý displej, jiná Wi-Fi) může být spojení mrtvé, i když se tváří živě.
            val zije = runCatching {
                x.ch.isConnected && x.ch.session.isConnected && (ted - x.naposledy < 10_000 || x.ch.stat(".") != null)
            }.getOrDefault(false)
            if (zije) return x.ch
        }
        odpojit(klic(p))
        if (p.heslo.isEmpty()) throw IOException("Uložené heslo k NAS nejde přečíst. Otevři „Spravovat připojení“, tužku u NAS a zadej heslo znovu.")
        return noveSpojeni(ctx, p).also { kanaly[klic(p)] = Spojeni(it, android.os.SystemClock.elapsedRealtime()) }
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
        s.setServerAliveInterval(10000)
        s.setServerAliveCountMax(2)
        try {
            s.connect(15000)
        } catch (e: JSchException) {
            runCatching { s.disconnect() }
            info.neznamy?.let { throw NeznamyServer(adresa, it) }
            throw e
        }
        potvrzene.remove(p.id)
        try {
            val ch = s.openChannel("sftp") as ChannelSftp
            ch.connect(15000)
            return ch
        } catch (e: Exception) {
            // Jinak by přihlášení zůstala viset a server by časem další odmítl.
            runCatching { s.disconnect() }
            throw IOException("Přihlášení prošlo, ale NAS nepovolil přenos souborů (SFTP): ${e.message}")
        }
    }

    fun odpojit(id: String) {
        // Mimo hlavní vlákno a bez čekání na běžící operaci, ať se obrazovka nikdy nezasekne.
        kanaly.remove(id)?.let { x -> Thread { zavrit(x.ch) }.start() }
    }

    /** Běžící přenos na pozadí se neruší. */
    fun odpojitVse() = kanaly.keys.toList().filter { !it.endsWith(PRENOS) }.forEach { odpojit(it) }

    /** Odpověď serveru „tohle nejde“ spojení nepoškodí. Po jakékoli jiné chybě se už použít nesmí: odpovědi by se míchaly. */
    private fun spojeniVPoradku(e: Exception) = when (e) {
        is com.jcraft.jsch.SftpException -> e.cause == null && e.id in 1..8 && (e.id != ChannelSftp.SSH_FX_FAILURE || !e.message.isNullOrEmpty())
        else -> false
    }

    /** opakovat = operace jen čte, takže ji po výpadku jde bez rizika spustit znovu. */
    private fun <T> s(ctx: Context, p: Pripojeni, opakovat: Boolean = false, blok: (ChannelSftp) -> T): T = synchronized(zamky.getOrPut(klic(p)) { Any() }) {
        val ch = kanal(ctx, p)
        try {
            blok(ch).also { kanaly[klic(p)]?.naposledy = android.os.SystemClock.elapsedRealtime() }
        } catch (e: Zruseno) {
            odpojit(klic(p))
            throw e
        } catch (e: NeznamyServer) {
            throw e
        } catch (e: Exception) {
            if (spojeniVPoradku(e)) throw e
            odpojit(klic(p))
            // Knihovna zrušení uživatelem zabalí do vlastní chyby.
            generateSequence<Throwable>(e) { it.cause }.take(10).firstOrNull { it is Zruseno }?.let { throw it }
            if (!opakovat) throw e
            blok(kanal(ctx, p))
        }
    }

    fun spoj(a: String, b: String) = if (a.endsWith("/")) a + b else "$a/$b"
    fun rodic(c: String): String = c.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" }

    fun domov(ctx: Context, p: Pripojeni): String =
        s(ctx, p, opakovat = true) { ch -> if (p.slozka.isNotBlank()) p.slozka.trim() else ch.pwd() }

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

    fun seznam(ctx: Context, p: Pripojeni, cesta: String): List<VzdSoubor> = s(ctx, p, opakovat = true) { ch ->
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
            val tmp = Rozpracovane.nove(ctx, cil)
            try {
                Prubeh.text = "Stahuji ${l.name}"
                stahniStrom(ch, c, dir, tmp) { hotovo += it; Prubeh.krok(hotovo, celkem) }
                vysledky += Rozpracovane.hotovo(ctx, tmp, l)
            } catch (e: Exception) {
                Rozpracovane.zahod(ctx, tmp); throw e
            }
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
            if (l.length() != delka) throw IOException("${c.substringAfterLast('/')} se nestáhl celý")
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
        // Zbytky po přenosu, který kdysi přerušil výpadek.
        runCatching {
            val den = System.currentTimeMillis() / 1000 - 86_400
            polozky(ch, cilCesta).filter { it.filename.startsWith(".nahravam-") && it.attrs.isReg && it.attrs.mTime < den }.forEach { ch.rm(u(spoj(cilCesta, it.filename))) }
        }
        for (f in soubory) {
            Prubeh.text = "Nahrávám na NAS: ${f.name}"
            nahrajStrom(ch, f, volneVzd(ch, cilCesta, f.name)) { hotovo += it; Prubeh.krok(hotovo, celkem) }
        }
    }

    private fun nahrajStrom(ch: ChannelSftp, f: File, c: String, pricti: (Long) -> Unit) {
        if (f.isDirectory) {
            ch.mkdir(c)
            (f.listFiles() ?: throw IOException("Složku ${f.name} nejde přečíst")).forEach { nahrajStrom(ch, it, spoj(c, it.name), pricti) }
        } else {
            // Pod skrytým jménem, na místo až celý: neúplný soubor se nikdy netváří jako hotový.
            val cast = spoj(rodic(c), ".nahravam-${java.util.UUID.randomUUID()}")
            try {
                f.inputStream().use { ch.put(it, u(cast), Monitor(pricti), ChannelSftp.OVERWRITE) }
            } catch (e: Exception) {
                throw IOException("Nahrávání ${f.name} se přerušilo (${e.message}). Soubor na NAS není, zkus to znovu.", e)
            }
            if (Prubeh.zruseno) {
                runCatching { ch.rm(u(cast)) }
                throw Zruseno()
            }
            if (ch.stat(u(cast)).size != f.length()) { runCatching { ch.rm(u(cast)) }; throw IOException("${f.name} se nenahrál celý") }
            runCatching { ch.setMtime(u(cast), (f.lastModified() / 1000).toInt()) }
            if (existuje(ch, c)) { ch.rm(u(cast)); throw IOException("„${c.substringAfterLast('/')}“ mezitím na NAS vznikl, nic se nepřepsalo") }
            ch.rename(u(cast), u(c))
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

    /** Disky a sdílené složky, kde na Raspberry s OMV bývají data. Ve stromu od / by se hledaly těžko. */
    fun mista(ctx: Context, p: Pripojeni): List<Pair<String, String>> = s(ctx, p, opakovat = true) { ch ->
        fun slozky(c: String) = try {
            polozky(ch, c).filter { e -> !e.filename.startsWith(".") && (e.attrs.isDir || (e.attrs.isLink && runCatching { ch.stat(u(spoj(c, e.filename))).isDir }.getOrDefault(false))) }
                .map { it.filename to spoj(c, it.filename) }
        } catch (e: com.jcraft.jsch.SftpException) {
            if (spojeniVPoradku(e)) emptyList() else throw e
        }
        val disky = slozky("/srv").filter { it.first !in setOf("ftp", "salt", "pillar", "pool", "tftp") } + slozky("/media").flatMap { x -> slozky(x.second).ifEmpty { listOf(x) } } + slozky("/mnt")
        (disky + slozky("/sharedfolders") + slozky("/export")).map { nazev(it.first) to it.second }
    }

    /** OMV pojmenovává disky dev-disk-by-uuid-…, to nikomu nic neřekne. */
    fun nazev(jmeno: String): String = Regex("^dev-disk-by-(uuid|label|id)-(.+)$").find(jmeno)?.let { m ->
        if (m.groupValues[1] == "label") m.groupValues[2] else "Disk ${m.groupValues[2].takeLast(4)}"
    } ?: jmeno

    fun jmena(ctx: Context, p: Pripojeni, dir: String): Set<String> = s(ctx, p, opakovat = true) { ch -> polozky(ch, dir).mapTo(HashSet()) { it.filename } }

    // ---------- hledání ----------

    private val SYSTEMOVE = setOf("/proc", "/sys", "/dev", "/run")

    /** Projde strom po úrovních, takže blízké věci najde první. [davka] dostává položky průběžně z jiného vlákna. */
    fun projdi(ctx: Context, p: Pripojeni, koren: String, skryte: Boolean, bezi: () -> Boolean, davka: (List<VzdSoubor>) -> Unit) {
        val ch = noveSpojeni(ctx, p)
        try {
            val fronta = ArrayDeque(listOf(koren))
            var d = ArrayList<VzdSoubor>()
            var naposledy = System.nanoTime()
            while (fronta.isNotEmpty() && bezi()) {
                val dir = fronta.removeFirst()
                val l = try {
                    polozky(ch, dir)
                } catch (e: com.jcraft.jsch.SftpException) {
                    // Bez práva ke čtení: přeskočit, ostatní složky prohledat.
                    if (!spojeniVPoradku(e)) throw e
                    if (dir == koren) throw e
                    continue
                }
                for (e in l) {
                    if (!skryte && e.filename.startsWith(".")) continue
                    val c = spoj(dir, e.filename)
                    d += VzdSoubor(e.filename, c, e.attrs.isDir, e.attrs.size, e.attrs.mTime * 1000L)
                    if (e.attrs.isDir && !e.attrs.isLink && c !in SYSTEMOVE) fronta += c
                }
                if (d.isNotEmpty() && (d.size > 3000 || System.nanoTime() - naposledy > 500_000_000L)) { davka(d); d = ArrayList(); naposledy = System.nanoTime() }
            }
            if (d.isNotEmpty()) davka(d)
        } finally {
            zavrit(ch)
        }
    }

    // ---------- fotky a náhledy ----------

    private fun otisk(p: Pripojeni, v: VzdSoubor) = java.security.MessageDigest.getInstance("SHA-256")
        .digest("${p.host}|${p.port}|${v.cesta}|${v.zmeneno}|${v.velikost}".toByteArray()).take(16).joinToString("") { "%02x".format(it) }

    private fun orez(dir: File, nejvic: Long, krome: File) {
        val l = dir.listFiles().orEmpty().sortedBy { it.lastModified() }
        var celkem = l.sumOf { it.length() }
        for (f in l) { if (celkem <= nejvic) break; if (f != krome) { celkem -= f.length(); f.delete() } }
    }

    /** Celá fotka do soukromé mezipaměti; podruhé už se nestahuje. */
    fun fotka(ctx: Context, p: Pripojeni, v: VzdSoubor): File {
        val dir = File(ctx.cacheDir, "nas-foto").apply { mkdirs() }
        // Každý soubor ve vlastní složce, ať se při sdílení pošle pod svým jménem.
        val f = File(File(dir, otisk(p, v)), Zamky.bezpecneJmeno(v.jmeno))
        return foto {
            s(ctx, p, opakovat = true) { ch ->
                if (f.length() != v.velikost || v.velikost == 0L) {
                    f.parentFile!!.mkdirs()
                    val t = File(f.parentFile, ".cast")
                    try {
                        t.outputStream().use { ch.get(u(v.cesta), it) }
                        if (t.length() != ch.stat(u(v.cesta)).size) throw IOException("${v.jmeno} se nestáhl celý")
                        if (!t.renameTo(f)) throw IOException("${v.jmeno} nejde uložit do mezipaměti")
                    } finally {
                        t.delete()
                    }
                }
            }
            f.parentFile!!.setLastModified(System.currentTimeMillis())
            val l = dir.listFiles().orEmpty().sortedBy { it.lastModified() }
            fun vel(d: File) = d.listFiles().orEmpty().sumOf { it.length() }
            var celkem = l.sumOf { vel(it) }
            for (x in l) { if (celkem <= 200_000_000L) break; if (x != f.parentFile) { celkem -= vel(x); x.deleteRecursively() } }
            f
        }
    }

    /** null = náhled nejde udělat bez stahování velkého souboru. */
    fun nahled(ctx: Context, p: Pripojeni, v: VzdSoubor): android.graphics.Bitmap? {
        if (v.slozka || druhJmena(v.jmeno) != Druh.OBRAZEK || v.velikost <= 0) return null
        val dir = File(ctx.cacheDir, "nas-nahledy").apply { mkdirs() }
        val f = File(dir, otisk(p, v))
        if (f.exists()) android.graphics.BitmapFactory.decodeFile(f.path)?.let { return it }
        val b = (if (pripona(v.jmeno) in setOf("jpg", "jpeg")) vlozeny(ctx, p, v) else null)
            ?: (if (v.velikost <= 6_000_000) Nahledy.zeSouboru(fotka(ctx, p, v)) else null) ?: return null
        runCatching { f.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, it) }; orez(dir, 60_000_000, f) }
        return b
    }

    /** Foťáky ukládají malý náhled hned na začátek souboru, stačí stáhnout kousek místo celé fotky. */
    private fun vlozeny(ctx: Context, p: Pripojeni, v: VzdSoubor): android.graphics.Bitmap? {
        val zacatek = foto {
            s(ctx, p, opakovat = true) { ch ->
                ch.get(u(v.cesta)).use { i ->
                    val buf = ByteArray(minOf(131_072L, v.velikost).toInt())
                    var n = 0
                    while (n < buf.size) { val r = i.read(buf, n, buf.size - n); if (r < 0) break; n += r }
                    buf.copyOf(n)
                }
            }
        }
        return runCatching {
            val e = android.media.ExifInterface(zacatek.inputStream())
            val b = e.thumbnailBitmap ?: return null
            if (maxOf(b.width, b.height) < 120) return null
            val st = when (e.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) { 3, 4 -> 180f; 5, 6 -> 90f; 7, 8 -> 270f; else -> 0f }
            if (st == 0f) b else android.graphics.Bitmap.createBitmap(b, 0, 0, b.width, b.height, android.graphics.Matrix().apply { postRotate(st) }, true)
        }.getOrNull()
    }

    /** Po zamčení složky na NAS nesmí v telefonu zbýt náhledy z ní. */
    fun zapomenNahledy(ctx: Context) {
        File(ctx.cacheDir, "nas-foto").deleteRecursively()
        File(ctx.cacheDir, "nas-nahledy").deleteRecursively()
    }

    // ---------- koš na NAS ----------
    // <složka>/.Kos_Spravce/<čas>-<pořadí>/{.puvod, <jméno>}; vždy na stejném disku, takže se jen přejmenuje.

    data class VKosi(val dir: String, val jmeno: String, val puvodni: String, val slozka: Boolean, val kdy: Long)

    const val KOS = ".Kos_Spravce"
    private const val PUVOD = ".puvod"

    private fun znameKose(ctx: Context, p: Pripojeni): Set<String> = prefsKose(ctx).getStringSet(p.id, emptySet()).orEmpty()
    private fun prefsKose(ctx: Context) = ctx.getSharedPreferences("nas-kose", Context.MODE_PRIVATE)

    private fun predci(c: String) = generateSequence(rodic(c)) { if (it == "/") null else rodic(it) }.filter { it != "/" }.toList().asReversed()

    /** Vrátí, co je v koši, a cesty, u kterých to nešlo (typicky chybí právo zápisu nad složkou). */
    fun doKose(ctx: Context, p: Pripojeni, cesty: List<String>): Pair<List<VKosi>, List<String>> = s(ctx, p) { ch ->
        val hotovo = ArrayList<VKosi>()
        val neslo = ArrayList<String>()
        val spatne = HashSet<String>()
        val ted = System.currentTimeMillis()
        cesty.map { it.trimEnd('/') }.forEachIndexed { i, c ->
            val jmeno = c.substringAfterLast('/')
            var ok = false
            if (jmeno.isNotEmpty() && "/$KOS" !in c) for (a in predci(c)) {
                if (a in spatne) continue
                val kos = spoj(a, KOS)
                val d = spoj(kos, "$ted-$i")
                var nahore = false; var zalozeno = false
                try {
                    val at = try { ch.lstat(u(kos)) } catch (e: com.jcraft.jsch.SftpException) { if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) null else throw e }
                    if (at == null) { ch.mkdir(kos); nahore = true; runCatching { ch.chmod(448, u(kos)) } }
                    // Podstrčený odkaz by soubory odvedl jinam.
                    else if (!at.isDir) throw com.jcraft.jsch.SftpException(ChannelSftp.SSH_FX_PERMISSION_DENIED, "koš není složka")
                    ch.mkdir(d); zalozeno = true
                    ch.put(c.byteInputStream(), u(spoj(d, PUVOD)), ChannelSftp.OVERWRITE)
                    val dir = ch.lstat(u(c)).isDir
                    ch.rename(u(c), u(spoj(d, jmeno)))
                    hotovo += VKosi(d, jmeno, c, dir, ted)
                    val z = znameKose(ctx, p)
                    if (kos !in z) prefsKose(ctx).edit().putStringSet(p.id, z + kos).apply()
                    ok = true
                    break
                } catch (e: com.jcraft.jsch.SftpException) {
                    if (!spojeniVPoradku(e)) throw e
                    if (zalozeno) { runCatching { ch.rm(u(spoj(d, PUVOD))) }; runCatching { ch.rmdir(u(d)) } }
                    if (nahore) runCatching { ch.rmdir(u(kos)) }
                    spatne += a
                }
            }
            if (!ok) neslo += c
        }
        hotovo to neslo
    }

    fun obsahKose(ctx: Context, p: Pripojeni): List<VKosi> = s(ctx, p, opakovat = true) { ch ->
        // Po přeinstalaci aplikace se zná jen výchozí složka, proto se zkusí i nad ní.
        val domov = runCatching { if (p.slozka.isNotBlank()) p.slozka.trim() else ch.pwd() }.getOrNull()
        val kose = znameKose(ctx, p) + domov?.let { d -> (predci(d) + d).map { spoj(it, KOS) } }.orEmpty()
        kose.filter { existuje(ch, it) }.flatMap { kos ->
            polozky(ch, kos).filter { it.attrs.isDir && !it.attrs.isLink }.mapNotNull { e ->
                val d = spoj(kos, e.filename)
                val v = polozky(ch, d).firstOrNull { it.filename != PUVOD } ?: return@mapNotNull null
                val puvodni = runCatching { if (ch.lstat(u(spoj(d, PUVOD))).size > 8192) null else ch.get(u(spoj(d, PUVOD))).use { String(it.readBytes()) } }.getOrNull()
                    ?.takeIf { it.startsWith("/") && "/../" !in "$it/" && '\n' !in it } ?: spoj(rodic(kos), v.filename)
                VKosi(d, v.filename, puvodni, v.attrs.isDir, e.filename.substringBefore('-').toLongOrNull() ?: (e.attrs.mTime * 1000L))
            }
        }.sortedByDescending { it.kdy }
    }

    private fun vKosi(v: VKosi) { if (!Regex(".*/\\.Kos_Spravce/[0-9]+-[0-9]+$").matches(v.dir)) throw IOException("Tohle v koši není") }

    /** Vrátí na původní místo; obsazené jméno nepřepíše. */
    fun obnovitZKose(ctx: Context, p: Pripojeni, l: List<VKosi>) = s(ctx, p) { ch ->
        for (v in l) {
            vKosi(v)
            val cil = rodic(v.puvodni)
            for (a in predci(v.puvodni)) if (!existuje(ch, a)) ch.mkdir(a)
            ch.rename(u(spoj(v.dir, v.jmeno)), u(volneVzd(ch, cil, v.puvodni.substringAfterLast('/'))))
            runCatching { ch.rm(u(spoj(v.dir, PUVOD))) }
            runCatching { ch.rmdir(u(v.dir)) }
        }
    }

    fun smazatZKose(ctx: Context, p: Pripojeni, l: List<VKosi>) = s(ctx, p) { ch ->
        for (v in l) { vKosi(v); smazStrom(ch, v.dir, true); if (Prubeh.zruseno) throw Zruseno() }
    }

    /** Projde připojení krok za krokem a řekne, kde přesně to vázne. */
    fun zjistiPricinu(ctx: Context, p: Pripojeni): List<Pair<Boolean, String>> {
        val v = ArrayList<Pair<Boolean, String>>()
        odpojit(p.id)
        val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java)
        val nc = runCatching { cm.getNetworkCapabilities(cm.activeNetwork) }.getOrNull()
        val wifi = nc?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true
        val vpn = nc?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
        v += (wifi || vpn) to when { vpn -> "Telefon jede přes VPN"; wifi -> "Telefon je na Wi-Fi"; nc == null -> "Telefon není připojený k síti"; else -> "Telefon není na Wi-Fi, jede přes mobilní data" }
        val sock = java.net.Socket()
        try {
            sock.connect(java.net.InetSocketAddress(java.net.InetAddress.getByName(p.host), p.port), 6000)
            v += true to "NAS ${p.host} na portu ${p.port} odpovídá"
            sock.soTimeout = 6000
            val b = ByteArray(255)
            val n = try { sock.getInputStream().read(b) } catch (e: java.net.SocketTimeoutException) { -2 } catch (e: IOException) { -1 }
            val pozdrav = if (n > 0) String(b, 0, n, Charsets.ISO_8859_1).lineSequence().first().trim() else ""
            if (!pozdrav.startsWith("SSH-")) {
                v += false to when {
                    n == -1 -> "NAS spojení hned zavírá. Nejspíš tenhle telefon dočasně zablokoval kvůli opakovaným pokusům (fail2ban nebo ochrana SSH). Počkej 10 minut, nebo restartuj na NAS službu SSH."
                    n == -2 -> "Na portu ${p.port} se nikdo neozývá, SSH na NAS se možná zaseklo. Restartuj ho."
                    pozdrav.contains("Not allowed", true) || pozdrav.contains("MaxStartups", true) -> "NAS teď tenhle telefon odmítá kvůli předchozím pokusům. Počkej 10 minut."
                    else -> "Na portu ${p.port} není SSH, ale něco jiného: ${pozdrav.take(60)}"
                }
                return v
            }
            v += true to "Běží na něm SSH (${pozdrav.take(60)})"
        } catch (e: java.net.UnknownHostException) {
            v += false to "Adresu ${p.host} telefon nezná. Zkus místo jména IP adresu."; return v
        } catch (e: IOException) {
            val m = e.message.orEmpty()
            v += false to when {
                m.contains("refused", true) -> "NAS je zapnutý, ale na portu ${p.port} spojení odmítá. SSH na něm neběží, nebo tenhle telefon blokuje firewall."
                m.contains("unreach", true) || m.contains("EHOST", true) -> "K adrese ${p.host} vede cesta jen z domácí sítě, nebo je NAS vypnutý či má jinou IP adresu."
                else -> "NAS na adrese ${p.host} neodpovídá. Je zapnutý? Nezměnila se jeho IP adresa? (${m.take(80)})"
            }
            return v
        } finally {
            runCatching { sock.close() }
        }
        try {
            if (p.heslo.isEmpty()) { v += false to "Uložené heslo nejde přečíst, zadej ho znovu v úpravě připojení"; return v }
            val ch = noveSpojeni(ctx, p)
            try {
                v += true to "Přihlášení uživatele ${p.uzivatel} prošlo"
                val d = p.slozka.trim().ifEmpty { ch.pwd() }
                try { v += true to "Složka $d jde otevřít, položek: ${polozky(ch, d).size}" } catch (e: Exception) { v += false to "Složku $d nejde otevřít: ${chybaText(e)}" }
            } finally {
                zavrit(ch)
            }
        } catch (e: NeznamyServer) {
            v += false to "Otisk NAS ještě není potvrzený. Dej Zkusit znovu a potvrď ho."
        } catch (e: Exception) {
            v += false to "${chybaText(e)}\n(${e.javaClass.simpleName}: ${e.message.orEmpty().take(160)})"
        }
        return v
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
