package cz.sperlich.soubory

import android.content.Context
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.SftpProgressMonitor
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/*
 * Jednosměrná záloha: co je v telefonu nové nebo změněné, zkopíruje se do cíle.
 * - V cíli se nikdy nic nemaže. Přepisovaný soubor se napřed odsune do _STARSI_VERZE/<datum>.
 * - Soubor se nahrává pod dočasným jménem a na místo se přesune, až když je celý.
 * - Přerušené nahrávání příště naváže.
 */

class InfoSouboru(val velikost: Long, val zmeneno: Long)

/** Cíl zálohy. Cesty jsou relativní k jeho kořeni a oddělené lomítkem. */
abstract class CilZalohy : Closeable {
    protected val slozky = HashSet<String>()

    abstract fun existuje(rel: String): Boolean
    abstract fun presun(z: String, na: String)
    protected abstract fun vytvorSlozku(rel: String)
    abstract fun smazCast(jmeno: String)
    /** Zapíše soubor pod dočasné jméno do kořene; když tam kus z minula je, naváže. */
    abstract fun zapisCast(f: File, jmeno: String, krok: (Long) -> Unit)
    abstract fun zapisZnacku(text: String)
    /** Soubory v cíli kromě pomocných věcí zálohy. */
    abstract fun seznam(kontrola: () -> Unit): Map<String, InfoSouboru>
    abstract fun casti(): List<String>
    abstract fun stahni(rel: String, cil: File, krok: (Long) -> Unit)
    abstract fun volno(): Long?
    /** Připraví kořen. Vyhodí chybu, když je uvnitř zamčené složky. */
    abstract fun priprav()

    fun zajisti(rel: String) {
        if (rel.isEmpty() || rel in slozky) return
        zajisti(rel.substringBeforeLast('/', ""))
        if (!existuje(rel)) vytvorSlozku(rel)
        slozky += rel
    }

    companion object {
        const val VERZE = "_STARSI_VERZE"
        const val ZNACKA = ".zaloha-spravce"
        const val CAST = ".zaloha-cast-"
        fun pomocne(jmeno: String) = jmeno == VERZE || jmeno == Nas.KOS || jmeno == ZNACKA || jmeno.startsWith(CAST)
        const val V_ZAMKU = "Cíl je uvnitř zamčené složky, tam zálohovat nejde. Vyber jinou složku."
    }
}

class LokalniCil(private val koren: File) : CilZalohy() {
    private fun f(rel: String) = if (rel.isEmpty()) koren else File(koren, rel)

    override fun priprav() {
        if (generateSequence(koren) { it.parentFile }.any { File(it, Zamek.SLOZKA).isDirectory }) throw ChybaProCloveka(V_ZAMKU)
        if (!koren.isDirectory && !koren.mkdirs()) throw ChybaProCloveka("Cílovou složku nejde vytvořit. Je SD karta v telefonu?")
    }

    override fun existuje(rel: String) = f(rel).exists()
    override fun presun(z: String, na: String) {
        if (f(na).exists() || !f(z).renameTo(f(na))) throw IOException("${z.substringAfterLast('/')} nejde přesunout")
    }
    override fun vytvorSlozku(rel: String) { if (!f(rel).mkdir() && !f(rel).isDirectory) throw IOException("Složku $rel nejde vytvořit") }
    override fun smazCast(jmeno: String) { f(jmeno).delete() }
    override fun zapisZnacku(text: String) = f(ZNACKA).writeText(text)
    override fun casti() = koren.list().orEmpty().filter { it.startsWith(CAST) }
    override fun volno(): Long? = koren.usableSpace.takeIf { it > 0 }

    override fun zapisCast(f: File, jmeno: String, krok: (Long) -> Unit) {
        val c = f(jmeno)
        kopiruj(f, c, krok)
        c.setLastModified(f.lastModified())
    }

    private fun kopiruj(z: File, c: File, krok: (Long) -> Unit) {
        val buf = ByteArray(256 * 1024)
        z.inputStream().use { i ->
            FileOutputStream(c).use { o ->
                while (true) { val n = i.read(buf); if (n < 0) break; o.write(buf, 0, n); krok(n.toLong()) }
                o.fd.sync()
            }
        }
        if (c.length() != z.length()) throw IOException("${z.name} se nezkopíroval celý")
    }

    override fun seznam(kontrola: () -> Unit): Map<String, InfoSouboru> {
        val out = HashMap<String, InfoSouboru>()
        fun projdi(d: File, rel: String) {
            kontrola()
            for (x in d.listFiles() ?: throw IOException("Složku ${d.name} v záloze nejde přečíst")) {
                if (rel.isEmpty() && pomocne(x.name)) continue
                val r = if (rel.isEmpty()) x.name else "$rel/${x.name}"
                if (x.isDirectory) { slozky += r; projdi(x, r) } else out[r] = InfoSouboru(x.length(), x.lastModified())
            }
        }
        projdi(koren, "")
        return out
    }

    override fun stahni(rel: String, cil: File, krok: (Long) -> Unit) = kopiruj(f(rel), cil, krok)
    override fun close() {}
}

/** Má vlastní spojení, aby záloha nezdržovala procházení NAS a zavření aplikace ji neutnulo. */
class NasCil(private val ctx: Context, private val p: Pripojeni, private val koren: String, private val bezi: () -> Boolean) : CilZalohy() {
    private var ch: ChannelSftp? = null

    private fun k(): ChannelSftp = ch?.takeIf { it.isConnected && it.session.isConnected } ?: run {
        close()
        if (p.heslo.isEmpty()) throw ChybaProCloveka("Uložené heslo k NAS nejde přečíst, zadej ho znovu v úpravě připojení")
        Nas.noveSpojeni(ctx, p).also { ch = it }
    }

    private fun c(rel: String) = sftpUvod(plna(rel))
    private fun plna(rel: String) = if (rel.isEmpty()) koren else Nas.spoj(koren, rel)

    private fun je(cesta: String) = try {
        k().stat(sftpUvod(cesta)); true
    } catch (e: SftpException) {
        if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) false else throw e
    }

    override fun priprav() {
        val cesty = generateSequence(koren.trimEnd('/').ifEmpty { "/" }) { if (it == "/") null else Nas.rodic(it) }.toList()
        if (cesty.any { je(Nas.spoj(it, Zamek.SLOZKA)) }) throw ChybaProCloveka(V_ZAMKU)
        for (x in cesty.reversed()) if (!je(x)) try {
            k().mkdir(x)
        } catch (e: SftpException) {
            throw ChybaProCloveka("Složku $x na NAS nejde vytvořit, uživatel ${p.uzivatel} tam nejspíš nemá právo zápisu")
        }
    }

    override fun existuje(rel: String) = je(plna(rel))
    override fun presun(z: String, na: String) {
        // Některé servery by existující soubor tiše přepsaly.
        if (existuje(na)) throw IOException("$na už v záloze existuje")
        k().rename(c(z), c(na))
    }
    override fun vytvorSlozku(rel: String) = k().mkdir(plna(rel))
    override fun smazCast(jmeno: String) { k().rm(c(jmeno)) }
    override fun zapisZnacku(text: String) = k().put(text.byteInputStream(), c(ZNACKA), ChannelSftp.OVERWRITE)
    override fun casti() = polozky("").map { it.filename }.filter { it.startsWith(CAST) }
    override fun volno(): Long? = runCatching { k().statVFS(sftpUvod(koren)).availForNonRoot * 1024 }.getOrNull()

    private inner class Mon(val krok: (Long) -> Unit) : SftpProgressMonitor {
        override fun init(op: Int, src: String?, dest: String?, max: Long) {}
        override fun count(n: Long): Boolean { krok(n); return bezi() }
        override fun end() {}
    }

    override fun zapisCast(f: File, jmeno: String, krok: (Long) -> Unit) {
        val hotovo = try { k().stat(c(jmeno)).size } catch (e: SftpException) { if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) 0L else throw e }
        // Dočasné jméno obsahuje otisk cesty, velikosti i času, takže kus z minula patří ke stejnému souboru.
        val navazat = hotovo in 1 until f.length()
        if (navazat) krok(hotovo)
        if (hotovo != f.length() || hotovo == 0L)
            f.inputStream().use { k().put(it, c(jmeno), Mon(krok), if (navazat) ChannelSftp.RESUME else ChannelSftp.OVERWRITE) }
        if (!bezi()) throw Zruseno()
        val v = k().stat(c(jmeno)).size
        if (v != f.length()) { runCatching { smazCast(jmeno) }; throw IOException("${f.name} se nenahrál celý") }
        runCatching { k().setMtime(c(jmeno), (f.lastModified() / 1000).toInt()) }
    }

    private fun polozky(rel: String) = k().ls(c(rel)).map { it as ChannelSftp.LsEntry }.filter { it.filename != "." && it.filename != ".." }.onEach {
        if (!sftpJmenoOk(it.filename)) throw IOException("Server poslal neplatné jméno souboru")
    }

    override fun seznam(kontrola: () -> Unit): Map<String, InfoSouboru> {
        val out = HashMap<String, InfoSouboru>()
        fun projdi(rel: String) {
            kontrola()
            for (e in polozky(rel)) {
                if (rel.isEmpty() && pomocne(e.filename)) continue
                val r = if (rel.isEmpty()) e.filename else "$rel/${e.filename}"
                when {
                    e.attrs.isLink -> {}
                    e.attrs.isDir -> { slozky += r; projdi(r) }
                    else -> out[r] = InfoSouboru(e.attrs.size, (e.attrs.mTime.toLong() and 0xffffffffL) * 1000)
                }
            }
        }
        projdi("")
        return out
    }

    override fun stahni(rel: String, cil: File, krok: (Long) -> Unit) {
        val v = k().stat(c(rel)).size
        FileOutputStream(cil).use { k().get(c(rel), it, Mon(krok)); it.fd.sync() }
        if (!bezi()) throw Zruseno()
        if (cil.length() != v) throw IOException("${rel.substringAfterLast('/')} se nestáhl celý")
    }

    override fun close() {
        val x = ch ?: return
        ch = null
        runCatching { x.disconnect() }
        runCatching { x.session.disconnect() }
    }
}

class VysledekZalohy(val souboru: Int, val bajtu: Long, val chyby: List<String>, val nove: List<File> = emptyList())

/** Vlastní práce, bez závislosti na plánování a obrazovkách. */
class Zalohovani(private val zdroj: File, private val cil: CilZalohy, private val kontrola: () -> Unit, private val pokrok: (text: String, hotovo: Long, celkem: Long) -> Unit) {
    private val chyby = ArrayList<String>()

    private fun projdiTelefon(): Map<String, File> {
        val out = LinkedHashMap<String, File>()
        fun projdi(d: File, rel: String) {
            kontrola()
            val l = d.listFiles()
            if (l == null) { if (rel.isEmpty()) throw ChybaProCloveka("Složku ${d.name} v telefonu nejde přečíst"); chyby += "$rel: složku nejde přečíst"; return }
            for (x in l) {
                // Skryté věci jsou náhledy, koš a mezipaměti. Do soukromých dat aplikací systém nepustí.
                if (x.name.startsWith(".") || (rel == "Android" && x.name in setOf("data", "obb"))) continue
                val r = if (rel.isEmpty()) x.name else "$rel/${x.name}"
                if (x.isDirectory) projdi(x, r) else if (x.isFile) out[r] = x
            }
        }
        projdi(zdroj, "")
        return out
    }

    /** [ocekavam] = do cíle už se dřív zálohovalo. */
    fun zalohuj(id: String, ocekavam: Boolean): VysledekZalohy {
        if (!zdroj.isDirectory) throw ChybaProCloveka("Složka ${zdroj.path} v telefonu není")
        pokrok("Připravuji…", 0, 0)
        val mistni = projdiTelefon()
        // Odpojený disk v NAS zanechá prázdnou složku a záloha by zaplnila systémovou kartu.
        if (ocekavam && !cil.existuje(CilZalohy.ZNACKA))
            throw ChybaProCloveka("V cíli chybí předchozí záloha. Je disk v NAS (nebo SD karta) připojený? Pokud chceš začít znovu, otevři úpravu zálohy a ulož ji.")
        cil.priprav()
        pokrok("Porovnávám…", 0, 0)
        val vzdalene = cil.seznam(kontrola)
        val nove = mistni.filter { (r, f) -> vzdalene[r].let { it == null || it.velikost != f.length() || f.lastModified() > it.zmeneno + 2000 } }
            .entries.sortedWith(compareBy<Map.Entry<String, File>> { poradi(it.value.name) }.thenByDescending { it.value.lastModified() })
        val celkem = nove.sumOf { it.value.length() }
        val volno = cil.volno()
        if (volno != null && celkem > volno) throw ChybaProCloveka("V cíli není dost místa: potřeba ${velikost(celkem)}, volných ${velikost(volno)}")
        cil.zapisZnacku(id)
        val razitko = SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.ROOT).format(Date())
        var hotovo = 0L; var bajtu = 0L; var pocet = 0; var vRade = 0
        for ((i, x) in nove.withIndex()) {
            val (rel, f) = x
            kontrola()
            val zacatek = hotovo
            val delka = f.length(); val cas = f.lastModified()
            val text = "${i + 1} z ${nove.size}: ${f.name}"
            pokrok(text, hotovo, celkem)
            try {
                val cast = CilZalohy.CAST + otisk("$rel|$delka|$cas")
                cil.zapisCast(f, cast) { n -> kontrola(); hotovo += n; pokrok(text, hotovo, celkem) }
                if (f.length() != delka || f.lastModified() != cas) { cil.smazCast(cast); throw IOException("soubor se během zálohy měnil, zkusím to příště") }
                cil.zajisti(rel.substringBeforeLast('/', ""))
                if (rel in vzdalene) {
                    val stara = "${CilZalohy.VERZE}/$razitko/$rel"
                    cil.zajisti(stara.substringBeforeLast('/'))
                    cil.presun(rel, stara)
                }
                cil.presun(cast, rel)
                pocet++; bajtu += delka; vRade = 0
            } catch (e: Exception) {
                zruseni(e)
                // Po chybě se odpovědi serveru můžou míchat, další soubor si otevře nové spojení.
                cil.close()
                // Mezitím smazaný soubor není chyba zálohy.
                if (!f.exists()) { hotovo = zacatek + delka; continue }
                chyby += "$rel: ${chybaText(e)}"
                if (++vRade >= 5) throw e
            }
            hotovo = zacatek + delka
        }
        if (chyby.isEmpty()) runCatching { cil.casti().forEach { cil.smazCast(it) } }
        return VysledekZalohy(pocet, bajtu, chyby)
    }

    /** Vrátí do telefonu jen soubory, které v něm nejsou. Existujících se nedotkne. */
    fun obnov(): VysledekZalohy {
        pokrok("Porovnávám…", 0, 0)
        if (!cil.existuje(CilZalohy.ZNACKA)) throw ChybaProCloveka("V cíli žádná záloha není. Je disk připojený?")
        if (!zdroj.isDirectory && !zdroj.mkdirs()) throw ChybaProCloveka("Složku ${zdroj.path} nejde vytvořit")
        val chybi = cil.seznam(kontrola).filter { !File(zdroj, it.key).exists() }.entries.sortedBy { it.key }
        val celkem = chybi.sumOf { it.value.velikost }
        if (celkem > zdroj.usableSpace) throw ChybaProCloveka("V telefonu není dost místa: potřeba ${velikost(celkem)}")
        var hotovo = 0L; var bajtu = 0L; var vRade = 0
        val nove = ArrayList<File>()
        for ((i, x) in chybi.withIndex()) {
            kontrola()
            val zacatek = hotovo
            val f = File(zdroj, x.key)
            val tmp = File(zdroj, CilZalohy.CAST + otisk(x.key))
            val text = "${i + 1} z ${chybi.size}: ${f.name}"
            try {
                cil.stahni(x.key, tmp) { n -> kontrola(); hotovo += n; pokrok(text, hotovo, celkem) }
                f.parentFile?.mkdirs()
                tmp.setLastModified(x.value.zmeneno)
                if (f.exists() || !tmp.renameTo(f)) throw IOException("soubor nejde uložit")
                nove += f; bajtu += x.value.velikost; vRade = 0
            } catch (e: Exception) {
                tmp.delete()
                zruseni(e)
                chyby += "${x.key}: ${chybaText(e)}"
                cil.close()
                if (++vRade >= 5) throw e
            }
            hotovo = zacatek + x.value.velikost
        }
        return VysledekZalohy(nove.size, bajtu, chyby, nove)
    }

    // Knihovna zrušení zabalí do vlastní chyby.
    private fun zruseni(e: Throwable) { generateSequence(e) { it.cause }.take(10).firstOrNull { it is Zruseno }?.let { throw it } }

    /** U trezoru a zamčených složek nejdřív klíč a seznam až po datech, ať je i nedokončená záloha použitelná. */
    private fun poradi(j: String) = when { j.startsWith("klic") -> 0; j.startsWith("index.") -> 2; else -> 1 }

    private fun otisk(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
}
