package cz.sperlich.soubory

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.security.DigestInputStream
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Base64
import java.util.UUID
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/*
 * Zamčená složka (v telefonu i na NAS). Tenhle soubor nezávisí na Androidu, aby šel testovat na počítači.
 *
 * Moje složka/
 *   ODEMKNOUT.html      stránka pro prohlížeč na počítači (dešifruje přímo v něm)
 *   _ZAMEK/klic.json    hlavní klíč zabalený kódem a záchranným kódem (klic-2.json je kopie)
 *   _ZAMEK/index.bin    zašifrovaný seznam: jména, podsložky, velikosti
 *   _ZAMEK/data/<id>    zašifrované soubory (formát TRZ1, viz Krypto); uvnitř na začátku
 *                       délka(4) | JSON se jménem – takže seznam jde obnovit i bez index.bin
 */

class PolSkladu(val jmeno: String, val slozka: Boolean, val odkaz: Boolean, val velikost: Long, val zmeneno: Long)

/** Přístup k souborům jedné složky. Cesty jsou relativní, "" je složka sama. */
interface Sklad {
    fun seznam(cesta: String): List<PolSkladu>
    fun existuje(cesta: String): Boolean
    fun cti(cesta: String): InputStream
    fun pis(cesta: String): OutputStream
    fun mkdir(cesta: String)
    fun prejmenuj(z: String, na: String)
    fun smaz(cesta: String)
    fun smazSlozku(cesta: String)
    fun nastavCas(cesta: String, ms: Long)
    fun zavri() {}
}

class LokalniSklad(private val koren: File) : Sklad {
    private fun f(c: String) = if (c.isEmpty()) koren else File(koren, c)

    override fun seznam(cesta: String): List<PolSkladu> =
        (f(cesta).listFiles() ?: throw IOException("Složku $cesta nejde přečíst")).map {
            PolSkladu(it.name, it.isDirectory, java.nio.file.Files.isSymbolicLink(it.toPath()), it.length(), it.lastModified())
        }

    override fun existuje(cesta: String) = f(cesta).exists()
    override fun cti(cesta: String): InputStream = FileInputStream(f(cesta))
    override fun pis(cesta: String): OutputStream = object : FileOutputStream(f(cesta)) {
        private var zavreno = false
        override fun close() {
            if (!zavreno) { zavreno = true; runCatching { fd.sync() } }
            super.close()
        }
    }

    override fun mkdir(cesta: String) {
        if (!f(cesta).isDirectory && !f(cesta).mkdirs()) throw IOException("Nelze vytvořit složku $cesta")
    }

    override fun prejmenuj(z: String, na: String) {
        if (!f(z).renameTo(f(na))) throw IOException("Nelze přejmenovat $z")
    }

    override fun smaz(cesta: String) { if (!f(cesta).delete()) throw IOException("Nelze smazat $cesta") }
    override fun smazSlozku(cesta: String) = smaz(cesta)
    override fun nastavCas(cesta: String, ms: Long) { f(cesta).setLastModified(ms) }
}

/** Položka v zamčené složce. Prázdné id = prázdná podsložka. */
data class VZamku(val id: String, val cesta: String, val velikost: Long, val zmeneno: Long) {
    val slozka get() = id.isEmpty()
    val jmeno get() = cesta.substringAfterLast('/')
}

class VolnySoubor(val cesta: String, val velikost: Long, val zmeneno: Long)

typealias Krok = (hotovo: Long, celkem: Long) -> Unit

/** Operace jsou synchronizované: spojení s NAS snese vždy jen jednu najednou. */
class Zamek private constructor(val sklad: Sklad, val id: String, private val klic: SecretKey) {

    @Volatile var polozky: List<VZamku> = emptyList()
        private set

    val hlavniKlic: ByteArray get() = klic.encoded

    companion object {
        const val SLOZKA = "_ZAMEK"
        const val STRANKA = "ODEMKNOUT.html"
        private const val DATA = "$SLOZKA/data"
        private const val KLIC = "$SLOZKA/klic.json"
        private const val KLIC2 = "$SLOZKA/klic-2.json"
        private const val INDEX = "$SLOZKA/index.bin"
        private const val INDEX_ZAL = "$SLOZKA/index.zal"
        private const val ITERACE = 600_000
        private const val DAVKA_KUSU = 25
        private const val DAVKA_BAJTU = 256L shl 20
        private const val ABECEDA = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

        fun jeZamcena(s: Sklad) = s.existuje(KLIC) || s.existuje(KLIC2)

        /** null = kód je v pořádku, jinak důvod, proč nestačí. Zašifrovaná data jde zkoušet hádat bez omezení. */
        fun chybaKodu(kod: String): String? = when {
            kod.length < 8 -> "Aspoň 8 znaků"
            kod.all { it.isDigit() } && kod.length < 12 -> "Jen z číslic musí mít aspoň 12 znaků – nebo přidej písmena"
            else -> null
        }

        private fun b64(b: ByteArray) = Base64.getEncoder().encodeToString(b)
        private fun zB64(s: String) = Base64.getDecoder().decode(s)

        /** Kód se nejdřív převede na SHA-256 v hex, aby diakritika dala všude stejný výsledek. */
        private fun odvod(kod: String, salt: ByteArray, iter: Int): SecretKey {
            val h = MessageDigest.getInstance("SHA-256")
                .digest(Normalizer.normalize(kod, Normalizer.Form.NFC).toByteArray(Charsets.UTF_8))
            val hex = h.joinToString("") { "%02x".format(it.toInt() and 0xff) }.toCharArray()
            val k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(hex, salt, iter, 256)).encoded
            return SecretKeySpec(k, "AES")
        }

        private fun zabal(kod: String, master: ByteArray): JSONObject {
            val salt = Krypto.nahodne(16)
            val iv = Krypto.nahodne(12)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, odvod(kod, salt, ITERACE), GCMParameterSpec(128, iv))
            return JSONObject().put("salt", b64(salt)).put("iter", ITERACE).put("iv", b64(iv)).put("klic", b64(c.doFinal(master)))
        }

        private fun rozbal(kod: String, o: JSONObject): ByteArray? {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(
                Cipher.DECRYPT_MODE, odvod(kod, zB64(o.getString("salt")), o.getInt("iter")),
                GCMParameterSpec(128, zB64(o.getString("iv")))
            )
            return try { c.doFinal(zB64(o.getString("klic"))) } catch (e: AEADBadTagException) { null }
        }

        private fun novyZachranny(): String {
            val b = Krypto.nahodne(32)
            return (0 until 32).joinToString("") { ABECEDA[b[it].toInt() and 31].toString() }.chunked(4).joinToString("-")
        }

        private fun upravZachranny(s: String): String? {
            val c = s.uppercase().filter { it in ABECEDA }
            return if (c.length == 32) c.chunked(4).joinToString("-") else null
        }

        private fun ulozKlic(s: Sklad, o: JSONObject) {
            val b = o.toString().toByteArray()
            for (cil in listOf(KLIC2, KLIC)) {
                val tmp = "$cil.tmp"
                s.pis(tmp).use { it.write(b) }
                if (!s.cti(tmp).use { it.readBytes() }.contentEquals(b)) throw IOException("Klíč se nepodařilo uložit")
                if (s.existuje(cil)) s.smaz(cil)
                s.prejmenuj(tmp, cil)
            }
        }

        fun nactiKlic(s: Sklad): JSONObject {
            for (c in listOf(KLIC, KLIC2)) {
                runCatching { JSONObject(String(s.cti(c).use { it.readBytes() })) }.getOrNull()
                    ?.takeIf { it.has("kod") && it.has("zaloha") }?.let { return it }
            }
            throw IOException("Soubor s klíčem (_ZAMEK/klic.json) chybí nebo je poškozený")
        }

        /** Připraví zámek v prázdném stavu. Vrací zámek a záchranný kód; soubory zašifruje až [zasifrujVolne]. */
        fun zaloz(s: Sklad, kod: String, stranka: ByteArray): Pair<Zamek, String> {
            chybaKodu(kod)?.let { throw IOException(it) }
            if (jeZamcena(s)) throw IOException("Složka už je zamčená")
            val master = Krypto.nahodne(32)
            val z = Zamek(s, UUID.randomUUID().toString(), SecretKeySpec(master, "AES"))
            z.projdiVolne() // odmítne vnořený zámek dřív, než se něco změní
            s.mkdir(SLOZKA)
            s.mkdir(DATA)
            z.zapisIndex(emptyList())
            val zachranny = novyZachranny()
            ulozKlic(s, JSONObject().put("verze", 1).put("id", z.id).put("kod", zabal(kod, master)).put("zaloha", zabal(zachranny, master)))
            s.pis(STRANKA).use { it.write(stranka) }
            return z to zachranny
        }

        /** Odemkne kódem nebo záchranným kódem. null = špatný kód. */
        fun odemkni(s: Sklad, kod: String): Zamek? {
            val o = nactiKlic(s)
            val master = rozbal(kod, o.getJSONObject("kod"))
                ?: upravZachranny(kod)?.let { rozbal(it, o.getJSONObject("zaloha")) } ?: return null
            return otevri(s, o.getString("id"), master)
        }

        /** Odemkne hlavním klíčem, který uvolnil otisk prstu. */
        fun otevri(s: Sklad, id: String, master: ByteArray): Zamek =
            Zamek(s, id, SecretKeySpec(master, "AES")).also { it.nactiIndex() }

        fun volnaCesta(cesta: String, obsazene: (String) -> Boolean): String {
            if (!obsazene(cesta)) return cesta
            val dir = cesta.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            val jm = cesta.substringAfterLast('/')
            val t = jm.lastIndexOf('.')
            val zaklad = if (t > 0) jm.substring(0, t) else jm
            val pr = if (t > 0) jm.substring(t) else ""
            var i = 1
            while (obsazene("$dir$zaklad ($i)$pr")) i++
            return "$dir$zaklad ($i)$pr"
        }
    }

    @Synchronized
    fun zmenKod(novy: String) {
        chybaKodu(novy)?.let { throw IOException(it) }
        ulozKlic(sklad, nactiKlic(sklad).put("kod", zabal(novy, klic.encoded)))
    }

    // ---------- seznam ----------

    private fun json(p: VZamku) =
        JSONObject().put("id", p.id).put("cesta", p.cesta).put("velikost", p.velikost).put("zmeneno", p.zmeneno)

    private fun zJson(o: JSONObject): VZamku {
        val c = o.getString("cesta")
        if (c.isEmpty() || c.split('/').any { it.isEmpty() || it == "." || it == ".." }) throw IOException("Neplatné jméno v zámku")
        return VZamku(o.getString("id"), c, o.getLong("velikost"), o.getLong("zmeneno"))
    }

    private fun rozlustiIndex(b: ByteArray): List<VZamku> {
        val a = JSONArray(String(Krypto.desifrovatBajty(b, klic)))
        return (0 until a.length()).map { zJson(a.getJSONObject(it)) }
    }

    @Synchronized
    fun nactiIndex() {
        polozky = if (sklad.existuje(INDEX)) {
            // Výpadek spojení (chyba čtení) vyletí ven; obnova jen když je poškozený samotný obsah.
            val b = sklad.cti(INDEX).use { it.readBytes() }
            runCatching { rozlustiIndex(b) }.getOrElse { obnovIndex() }
        } else obnovIndex()
    }

    /** Seznam chybí nebo je poškozený: jména se poskládají znovu z hlaviček zašifrovaných souborů. */
    private fun obnovIndex(): List<VZamku> {
        val slozky = runCatching { rozlustiIndex(sklad.cti(INDEX_ZAL).use { it.readBytes() }).filter { it.slozka } }.getOrDefault(emptyList())
        val nove = ArrayList<VZamku>()
        for (p in sklad.seznam(DATA)) {
            // Stačí první blok (1 MB); bajt navíc říká, že za ním ještě něco je.
            val zacatek = sklad.cti("$DATA/${p.jmeno}").use { v ->
                val b = ByteArray(Krypto.PRVNI_BLOK + 1)
                var n = 0
                while (n < b.size) { val r = v.read(b, n, b.size - n); if (r < 0) break; n += r }
                b.copyOf(n)
            }
            val v = MetaVystup(p.jmeno, null)
            runCatching { Krypto.desifrovat(ByteArrayInputStream(zacatek), v, klic) }
            v.meta?.let { nove += zJson(it) }
        }
        val vysl = slozky + pridejBezKolize(emptyList(), nove)
        zapisIndex(vysl)
        return vysl
    }

    private fun zapisIndex(l: List<VZamku>) {
        val a = JSONArray()
        l.forEach { a.put(json(it)) }
        val b = Krypto.zasifrovatBajty(a.toString().toByteArray(), klic)
        val tmp = "$INDEX.tmp"
        sklad.pis(tmp).use { it.write(b) }
        if (!sklad.cti(tmp).use { it.readBytes() }.contentEquals(b)) throw IOException("Seznam zámku se nepodařilo uložit")
        if (sklad.existuje(INDEX)) {
            if (sklad.existuje(INDEX_ZAL)) sklad.smaz(INDEX_ZAL)
            sklad.prejmenuj(INDEX, INDEX_ZAL)
        }
        sklad.prejmenuj(tmp, INDEX)
        polozky = l
    }

    /** Před každou změnou se seznam načte znovu – mohl ho mezitím změnit druhý telefon. */
    private fun zmenIndex(zmena: (List<VZamku>) -> List<VZamku>) {
        nactiIndex()
        zapisIndex(zmena(polozky))
    }

    // ---------- šifrování ----------

    private class MetaHotovo : RuntimeException()

    /** Oddělí hlavičku se jménem od obsahu a ověří, že soubor patří k danému id. */
    private class MetaVystup(val id: String, val cil: OutputStream?) : OutputStream() {
        private var hlava: ByteArrayOutputStream? = ByteArrayOutputStream()
        var meta: JSONObject? = null
        var delka = 0L
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            val h = hlava
            if (h == null) { cil?.write(b, off, len); delka += len; return }
            h.write(b, off, len)
            val x = h.toByteArray()
            if (x.size < 4) return
            val n = ByteBuffer.wrap(x).int
            if (n < 2 || n > 1 shl 20) throw IOException("Poškozený soubor v zámku")
            if (x.size < 4 + n) return
            val m = JSONObject(String(x, 4, n))
            if (m.getString("id") != id) throw IOException("Soubor v zámku byl zaměněn")
            meta = m
            hlava = null
            if (cil == null) throw MetaHotovo()
            write(x, 4 + n, x.size - 4 - n)
        }
        override fun flush() { cil?.flush() }
    }

    private class Pocitadlo(v: InputStream, val pricti: (Long) -> Unit) : FilterInputStream(v) {
        var n = 0L
        override fun read(): Int = super.read().also { if (it >= 0) { n++; pricti(1) } }
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            super.read(b, off, len).also { if (it > 0) { n += it; pricti(it.toLong()) } }
    }

    private class Hash : OutputStream() {
        val d: MessageDigest = MessageDigest.getInstance("SHA-256")
        override fun write(b: Int) = d.update(b.toByte())
        override fun write(b: ByteArray, off: Int, len: Int) = d.update(b, off, len)
    }

    /** Zašifruje jeden soubor a hned ho z úložiště přečte zpátky a porovná. Teprve pak smí zmizet originál. */
    private fun zasifruj(cesta: String, delka: Long, zmeneno: Long, otevri: () -> InputStream, pricti: (Long) -> Unit): VZamku {
        val id = UUID.randomUUID().toString()
        val cil = "$DATA/$id"
        try {
            val hlava = json(VZamku(id, cesta, delka, zmeneno)).toString().toByteArray()
            val predpona = ByteBuffer.allocate(4 + hlava.size).putInt(hlava.size).put(hlava).array()
            val d = MessageDigest.getInstance("SHA-256")
            var n = 0L
            otevri().use { v ->
                val p = Pocitadlo(v, pricti)
                sklad.pis(cil).use { o -> Krypto.sifrovat(SequenceInputStream(ByteArrayInputStream(predpona), DigestInputStream(p, d)), o, klic) }
                n = p.n
            }
            if (delka >= 0 && n != delka) throw IOException("Soubor $cesta se během šifrování změnil nebo se nenačetl celý")
            val h = Hash()
            val kontrola = object : OutputStream() {
                override fun write(b: Int) = h.write(b)
                override fun write(b: ByteArray, off: Int, len: Int) { h.write(b, off, len); pricti(len.toLong()) }
            }
            sklad.cti(cil).use { Krypto.desifrovat(it, MetaVystup(id, kontrola), klic) }
            if (!h.d.digest().contentEquals(d.digest())) throw IOException("Kontrola souboru $cesta neprošla")
            return VZamku(id, cesta, n, zmeneno)
        } catch (e: Exception) {
            runCatching { sklad.smaz(cil) }
            throw e
        }
    }

    private class Volne(val soubory: List<VolnySoubor>, val slozky: List<String>, val prazdne: List<String>)

    private fun projdiVolne(): Volne {
        val f = ArrayList<VolnySoubor>()
        val d = ArrayList<String>()
        val prazdne = ArrayList<String>()
        fun jdi(c: String) {
            val l = sklad.seznam(c)
            if (c.isNotEmpty() && l.isEmpty()) prazdne += c
            for (p in l) {
                val x = if (c.isEmpty()) p.jmeno else "$c/${p.jmeno}"
                if (c.isEmpty() && (p.jmeno == SLOZKA || p.jmeno == STRANKA)) continue
                if (p.jmeno == SLOZKA) throw IOException("Uvnitř je už jiná zamčená složka: $c")
                when {
                    p.odkaz -> {}
                    p.slozka -> { d += x; jdi(x) }
                    else -> f += VolnySoubor(x, p.velikost, p.zmeneno)
                }
            }
        }
        jdi("")
        return Volne(f, d, prazdne)
    }

    /** Soubory, které ve složce leží nezašifrované (třeba je tam někdo nakopíroval z počítače). */
    @Synchronized
    fun volne(): List<VolnySoubor> = projdiVolne().soubory

    @Synchronized
    fun zasifrujVolne(krok: Krok) {
        val v = projdiVolne()
        val celkem = (v.soubory.sumOf { it.velikost } * 2).coerceAtLeast(1)
        var hotovo = 0L
        val davka = ArrayList<Pair<VolnySoubor, VZamku>>()
        fun uloz() {
            if (davka.isEmpty()) return
            zmenIndex { l -> pridejBezKolize(l, davka.map { it.second }) }
            davka.forEach { sklad.smaz(it.first.cesta) }
            davka.clear()
        }
        // Volné jméno se vybírá předem, aby v hlavičce souboru bylo totéž co v seznamu.
        nactiIndex()
        val jmena = polozky.mapTo(HashSet()) { it.cesta }
        try {
            for (s in v.soubory) {
                krok(hotovo, celkem)
                val cesta = volnaCesta(s.cesta) { it in jmena }
                jmena += cesta
                davka += s to zasifruj(cesta, s.velikost, s.zmeneno, { sklad.cti(s.cesta) }) { hotovo += it; krok(hotovo, celkem) }
                if (davka.size >= DAVKA_KUSU || davka.sumOf { it.first.velikost } >= DAVKA_BAJTU) uloz()
            }
        } finally {
            // Po přerušení uložit aspoň to, co už je ověřené; při dalším spuštění se pokračuje zbytkem.
            uloz()
        }
        if (v.prazdne.isNotEmpty()) zmenIndex { l ->
            l + v.prazdne.filter { p -> l.none { it.cesta == p || it.cesta.startsWith("$p/") } }.map { VZamku("", it, 0, 0) }
        }
        v.slozky.sortedByDescending { it.length }.forEach { c ->
            if (sklad.seznam(c).isEmpty()) sklad.smazSlozku(c)
        }
    }

    private fun pridejBezKolize(l: List<VZamku>, nove: List<VZamku>): List<VZamku> {
        val vysl = ArrayList(l)
        val jmena = l.mapTo(HashSet()) { it.cesta }
        for (n in nove) {
            val c = volnaCesta(n.cesta) { it in jmena }
            jmena += c
            vysl += n.copy(cesta = c)
        }
        return vysl
    }

    /** Přidá soubor odjinud (z telefonu) do dané podsložky. */
    @Synchronized
    fun pridej(cesta: String, delka: Long, otevri: () -> InputStream, pricti: (Long) -> Unit) {
        nactiIndex()
        val p = zasifruj(volnaCesta(cesta) { c -> polozky.any { it.cesta == c } }, delka, System.currentTimeMillis(), otevri, pricti)
        zmenIndex { pridejBezKolize(it, listOf(p)) }
    }

    @Synchronized
    fun desifrujDo(p: VZamku, cil: OutputStream, pricti: (Long) -> Unit = {}) {
        val m = MetaVystup(p.id, object : OutputStream() {
            override fun write(b: Int) = cil.write(b)
            override fun write(b: ByteArray, off: Int, len: Int) { cil.write(b, off, len); pricti(len.toLong()) }
            override fun flush() = cil.flush()
        })
        sklad.cti("$DATA/${p.id}").use { Krypto.desifrovat(it, m, klic) }
        if (m.delka != p.velikost) throw IOException("Soubor ${p.jmeno} není celý")
    }

    @Synchronized
    fun smaz(vyber: Collection<VZamku>) {
        val pryc = vyber.toSet()
        zmenIndex { l -> l.filter { it !in pryc } }
        vyber.filter { !it.slozka }.forEach { runCatching { sklad.smaz("$DATA/${it.id}") } }
    }

    /** Všechno dešifruje zpátky na původní místa a zámek odstraní. */
    @Synchronized
    fun zrus(krok: Krok) {
        nactiIndex()
        val celkem = polozky.sumOf { it.velikost }.coerceAtLeast(1)
        var hotovo = 0L
        val davka = ArrayList<VZamku>()
        fun mkdirs(c: String) {
            if (c.isEmpty() || sklad.existuje(c)) return
            mkdirs(c.substringBeforeLast('/', ""))
            sklad.mkdir(c)
        }
        fun uloz() { if (davka.isNotEmpty()) { smaz(davka.toList()); davka.clear() } }
        try {
            for (p in polozky) {
                krok(hotovo, celkem)
                if (p.slozka) { mkdirs(p.cesta); davka += p; continue }
                mkdirs(p.cesta.substringBeforeLast('/', ""))
                val cil = volnaCesta(p.cesta) { sklad.existuje(it) }
                val tmp = "$SLOZKA/obnova.tmp"
                val h = Hash()
                sklad.pis(tmp).use { o ->
                    desifrujDo(p, object : OutputStream() {
                        override fun write(b: Int) { o.write(b); h.write(b) }
                        override fun write(b: ByteArray, off: Int, len: Int) { o.write(b, off, len); h.write(b, off, len) }
                        override fun flush() = o.flush()
                    }) { hotovo += it; krok(hotovo, celkem) }
                }
                val h2 = Hash()
                sklad.cti(tmp).use { it.copyTo(h2, 1 shl 16) }
                if (!h.d.digest().contentEquals(h2.d.digest())) throw IOException("Kontrola souboru ${p.jmeno} neprošla")
                sklad.prejmenuj(tmp, cil)
                if (p.zmeneno > 0) runCatching { sklad.nastavCas(cil, p.zmeneno) }
                davka += p
                if (davka.size >= DAVKA_KUSU || davka.sumOf { it.velikost } >= DAVKA_BAJTU) uloz()
            }
        } finally {
            uloz()
        }
        if (polozky.isNotEmpty()) throw IOException("Něco v zámku zbylo, zámek proto zůstává")
        // Zbytky v data/ nejsou v seznamu (přerušené operace); klíč mažeme až úplně nakonec.
        sklad.seznam(DATA).forEach { sklad.smaz("$DATA/${it.jmeno}") }
        sklad.smazSlozku(DATA)
        val zbytek = sklad.seznam(SLOZKA).map { "$SLOZKA/${it.jmeno}" }
        (zbytek.filter { it != KLIC } + zbytek.filter { it == KLIC }).forEach { sklad.smaz(it) }
        sklad.smazSlozku(SLOZKA)
        if (sklad.existuje(STRANKA)) sklad.smaz(STRANKA)
    }
}
