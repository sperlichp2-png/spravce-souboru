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
import javax.crypto.Mac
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
    /** Vytvoří složku jedním nedělitelným krokem. false = nejde to, třeba už existuje. */
    fun mkdirNova(cesta: String): Boolean
    fun prejmenuj(z: String, na: String)
    fun smaz(cesta: String)
    fun smazSlozku(cesta: String)
    fun nastavCas(cesta: String, ms: Long)
    /** Donutí úložiště zapsat všechno z paměti na disk. false = neumí to potvrdit. */
    fun potvrd(): Boolean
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

    override fun mkdirNova(cesta: String) = f(cesta).mkdir()

    override fun prejmenuj(z: String, na: String) {
        if (!f(z).renameTo(f(na))) throw IOException("Nelze přejmenovat $z")
    }

    override fun smaz(cesta: String) { if (!f(cesta).delete()) throw IOException("Nelze smazat $cesta") }
    override fun smazSlozku(cesta: String) = smaz(cesta)
    override fun nastavCas(cesta: String, ms: Long) { f(cesta).setLastModified(ms) }
    override fun potvrd(): Boolean = runCatching {
        ProcessBuilder("sync").redirectErrorStream(true).start().waitFor() == 0
    }.getOrDefault(false)
}

/** Položka v zamčené složce. Prázdné id = prázdná podsložka. orig = kde ležel nezašifrovaný originál. */
data class VZamku(val id: String, val cesta: String, val velikost: Long, val zmeneno: Long, val orig: String = cesta) {
    val slozka get() = id.isEmpty()
    val jmeno get() = cesta.substringAfterLast('/')
}

class VolnySoubor(val cesta: String, val velikost: Long, val zmeneno: Long)

/** Co ve složce zbývá: nezašifrované soubory, originály už zašifrovaných a zašifrované soubory mimo seznam. */
class StavZamku(val nezasifrovane: Int, val originaly: Int, val sirotci: Int, val cizi: Boolean)

/** Jeden vadný soubor nezastaví ostatní; co se nepovedlo, je v [chyby]. */
class Vysledek(val hotovo: Int, val chyby: List<String>)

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
        private const val POSKOZENE = "$SLOZKA/poskozene"
        private const val VAROVANI = "$SLOZKA/NEMAZAT.txt"
        private const val PRACE = "$SLOZKA/prace"
        private const val PRACE_KDO = "$PRACE/kdo.txt"
        private val ITERACE_MEZE = 100_000..5_000_000
        private const val ITERACE = 600_000
        private const val DAVKA_KUSU = 25
        private const val DAVKA_BAJTU = 256L shl 20
        private const val ABECEDA = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"

        /** Když úložiště neumí zápis potvrdit, čeká se déle, než ho systém běžně drží jen v paměti (Linux 30 s). */
        var cekaniMs = 60_000L

        private fun trvale(s: Sklad) { if (!s.potvrd()) Thread.sleep(cekaniMs) }

        /** I samotná složka _ZAMEK znamená zámek: bez klíče se nesmí založit nový přes stará data. */
        fun jeZamcena(s: Sklad) = s.existuje(KLIC) || s.existuje(KLIC2) || (s.existuje(DATA) && s.seznam(DATA).isNotEmpty())

        /** null = kód je v pořádku, jinak důvod, proč nestačí. Zašifrovaná data jde zkoušet hádat bez omezení. */
        fun chybaKodu(kod: String): String? = when {
            kod.length < 10 -> "Aspoň 10 znaků"
            kod.all { it.isDigit() } && kod.length < 14 -> "Jen z číslic musí mít aspoň 14 znaků"
            kod.lowercase().toSet().size < 6 -> "Moc se opakují stejné znaky"
            SLABY.matches(kod) && kod.length < 16 -> "Jedno slovo s číslicemi uhodne počítač za chvíli. Dej aspoň tři slova nebo navržený kód."
            else -> null
        }

        /** Jedno slovo (jméno, "heslo"), kolem něj nanejvýš číslice a znaménka. */
        private val SLABY = Regex("""[^\p{L}]*\p{L}+[^\p{L}]*""")

        /** Náhodný kód ze slabik, dá se vyslovit i opsat: přes 50 bitů. */
        fun navrhniKod(): String {
            val s = "bdfghjklmnprstvz"
            val a = "aeiou"
            val r = java.security.SecureRandom()
            while (true) {
                val k = (1..4).joinToString("-") { (1..2).joinToString("") { "${s[r.nextInt(s.length)]}${a[r.nextInt(a.length)]}" } } + "-" + (10 + r.nextInt(90))
                if (chybaKodu(k) == null) return k
            }
        }

        /** Kdo se složkou pracuje; nastaví aplikace, aby po pádu poznala vlastní rozdělanou práci. */
        @Volatile var zarizeni = "neznámé"
        private val bezi = HashSet<String>()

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
            if (o.getInt("iter") !in ITERACE_MEZE) return null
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
                // Druhá kopie se přepíše, až když je první jistě na disku.
                trvale(s)
            }
        }

        private fun platny(o: JSONObject) = o.has("id") && o.has("kod") && o.has("zaloha")

        /** Podpis hlavním klíčem: pozná klíčový soubor poškozený nebo podstrčený, i když se odemyká otiskem. */
        private fun podpis(o: JSONObject, master: ByteArray): String {
            val m = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(master, "HmacSHA256")) }
            val casti = listOf("kod", "zaloha").flatMap { k ->
                val x = o.getJSONObject(k)
                listOf(x.getString("salt"), x.getInt("iter").toString(), x.getString("iv"), x.getString("klic"))
            }
            return b64(m.doFinal(("klic.json|" + o.getString("id") + "|" + casti.joinToString("|")).toByteArray()))
        }

        private fun podepsany(o: JSONObject, master: ByteArray) =
            runCatching { o.has("podpis") && o.getString("podpis") == podpis(o, master) }.getOrDefault(false)

        private fun zKopie(k: String?): JSONObject? = k?.let { x -> runCatching { JSONObject(x) }.getOrNull()?.takeIf { platny(it) } }

        private fun klice(s: Sklad): List<JSONObject> = listOf(KLIC, KLIC2).filter { s.existuje(it) }.mapNotNull { c ->
            val b = s.cti(c).use { it.readBytes() }
            runCatching { JSONObject(String(b)) }.getOrNull()?.takeIf { platny(it) }
        }

        /** Klíč ze složky; když chybí nebo je poškozený, obnoví se z kopie v telefonu (je zabalená kódem). */
        fun nactiKlic(s: Sklad, kopie: String? = null): JSONObject {
            klice(s).firstOrNull()?.let { return it }
            val o = zKopie(kopie)
                ?: throw IOException("Soubor s klíčem (_ZAMEK/klic.json) chybí nebo je poškozený. Zkus telefon, na kterém složku otevíráš, nebo zálohu.")
            ulozKlic(s, o)
            return o
        }

        /** Připraví zámek v prázdném stavu. Vrací zámek a záchranný kód; soubory zašifruje až [zasifrujVolne]. */
        fun zaloz(s: Sklad, kod: String, stranka: ByteArray): Pair<Zamek, String> {
            chybaKodu(kod)?.let { throw IOException(it) }
            if (jeZamcena(s)) throw IOException("Složka už je zamčená")
            if (!s.existuje(SLOZKA) && s.existuje(STRANKA)) throw IOException("Ve složce už je soubor $STRANKA, nejdřív ho přejmenuj")
            val master = Krypto.nahodne(32)
            val z = Zamek(s, UUID.randomUUID().toString(), SecretKeySpec(master, "AES"))
            z.projdiVolne() // odmítne vnořený zámek dřív, než se něco změní
            s.mkdir(SLOZKA)
            s.mkdir(DATA)
            z.zapisIndex(emptyList())
            val zachranny = novyZachranny()
            val o = JSONObject().put("verze", 1).put("id", z.id).put("kod", zabal(kod, master)).put("zaloha", zabal(zachranny, master))
            overKlic(o, "kod", kod, master)
            overKlic(o, "zaloha", zachranny, master)
            s.pis(VAROVANI).use { it.write("Tady jsou zašifrované soubory a klíč. Když tuhle složku smažeš nebo změníš, o soubory přijdeš.\r\n".toByteArray()) }
            ulozKlic(s, o.put("podpis", podpis(o, master)))
            s.pis(STRANKA).use { it.write(stranka) }
            return z to zachranny
        }

        /** Než se klíč uloží, ověří se, že ho daný kód opravdu otevře. */
        private fun overKlic(o: JSONObject, pole: String, kod: String, master: ByteArray) {
            if (rozbal(kod, JSONObject(o.toString()).getJSONObject(pole))?.contentEquals(master) != true) throw IOException("Kontrola klíče neprošla")
        }

        /** Odemkne kódem nebo záchranným kódem. null = špatný kód. */
        fun odemkni(s: Sklad, kod: String, kopie: String? = null): Zamek? {
            nactiKlic(s, kopie)
            // Kopie klíče se můžou lišit (přerušená změna kódu, poškození, podvrh), proto se zkusí všechny i ta z telefonu.
            for (o in klice(s) + listOfNotNull(zKopie(kopie))) {
                val master = runCatching {
                    rozbal(kod, o.getJSONObject("kod")) ?: upravZachranny(kod)?.let { rozbal(it, o.getJSONObject("zaloha")) }
                }.getOrNull() ?: continue
                val z = Zamek(s, o.getString("id"), SecretKeySpec(master, "AES"))
                z.nactiIndex()
                z.srovnejKlic(o)
                return z
            }
            return null
        }

        /** Odemkne hlavním klíčem, který uvolnil otisk prstu. */
        fun otevri(s: Sklad, id: String, master: ByteArray, kopie: String? = null): Zamek =
            Zamek(s, id, SecretKeySpec(master, "AES")).also { it.nactiIndex(); it.srovnejKlic(zKopie(kopie)) }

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

    // ---------- výlučný přístup ----------

    private var hloubka = 0

    /** Změny smí dělat vždy jen jedno zařízení: jedno by jinak mohlo mazat to, co druhé právě obnovuje. */
    private fun <T> prace(blok: () -> T): T {
        if (hloubka > 0) return blok()
        if (!synchronized(bezi) { bezi.add(id) }) throw IOException("V téhle složce už jedna operace běží, počkej na ni")
        try {
            if (!sklad.mkdirNova(PRACE)) {
                if (!sklad.existuje(PRACE)) throw IOException("Zámek tu už není nebo do složky nejde zapisovat")
                if (ciziPrace()) throw IOException("Se složkou právě pracuje jiné zařízení (nebo tam skončilo uprostřed)")
            }
            sklad.pis(PRACE_KDO).use { it.write(zarizeni.toByteArray()) }
            hloubka++
            try {
                return blok()
            } finally {
                hloubka--
                runCatching { uvolni() }
            }
        } finally {
            synchronized(bezi) { bezi.remove(id) }
        }
    }

    private fun ciziPrace() = sklad.existuje(PRACE) &&
        (!sklad.existuje(PRACE_KDO) || String(sklad.cti(PRACE_KDO).use { it.readBytes() }) != zarizeni)

    private fun uvolni() {
        if (sklad.existuje(PRACE_KDO)) sklad.smaz(PRACE_KDO)
        if (sklad.existuje(PRACE)) sklad.smazSlozku(PRACE)
    }

    /** Zruší cizí značku. Jen na výslovný pokyn, když druhé zařízení opravdu nepracuje. */
    @Synchronized
    fun prevezmi() = uvolni()

    // ---------- klíč ----------

    /** true = klíč na úložišti není v pořádku a nešel opravit; otisk funguje, ale kód by nemusel. */
    @Volatile var klicVadny = false
        private set

    /** Obě kopie klíče na úložišti mají být shodné a podepsané; jinak se přepíšou ověřenou. */
    private fun srovnejKlic(overeny: JSONObject?) {
        val l = klice(sklad)
        val vzor = when {
            overeny != null && podepsany(overeny, klic.encoded) -> overeny
            // Klíč bez podpisu (zkušební verze).
            overeny != null && !overeny.has("podpis") -> overeny.put("podpis", podpis(overeny, klic.encoded))
            else -> l.firstOrNull { podepsany(it, klic.encoded) }
        }
        if (vzor == null) { klicVadny = true; return }
        klicVadny = false
        val p = vzor.getString("podpis")
        if (l.size == 2 && l.all { podepsany(it, klic.encoded) && it.getString("podpis") == p }) return
        // Neopravený klíč nesmí zabránit otevření, zkusí se to příště.
        runCatching { prace { ulozKlic(sklad, vzor) } }
    }

    /** Ověřený klíčový soubor pro uložení kopie mimo úložiště, null = na úložišti žádný v pořádku není. */
    @Synchronized
    fun platnyKlic(): String? = klice(sklad).firstOrNull { podepsany(it, klic.encoded) }?.toString()

    /** Vrací nový záchranný kód, pokud se ten původní nedal zachovat. */
    @Synchronized
    fun zmenKod(novy: String): String? = prace {
        chybaKodu(novy)?.let { throw IOException(it) }
        val stary = klice(sklad).firstOrNull { podepsany(it, klic.encoded) }
        val o = JSONObject().put("verze", 1).put("id", id).put("kod", zabal(novy, klic.encoded))
        var zachranny: String? = null
        if (stary != null) o.put("zaloha", stary.getJSONObject("zaloha"))
        else {
            val n = novyZachranny()
            o.put("zaloha", zabal(n, klic.encoded))
            overKlic(o, "zaloha", n, klic.encoded)
            zachranny = n
        }
        overKlic(o, "kod", novy, klic.encoded)
        ulozKlic(sklad, o.put("podpis", podpis(o, klic.encoded)))
        klicVadny = false
        zachranny
    }

    /** Stránka pro počítač by mohla být podvržená a krást kód; vrátí ji do stavu z aplikace. true = lišila se. */
    @Synchronized
    fun srovnejStranku(b: ByteArray): Boolean {
        if (sklad.existuje(STRANKA) && sklad.cti(STRANKA).use { it.readBytes() }.contentEquals(b)) return false
        sklad.pis(STRANKA).use { it.write(b) }
        return true
    }

    // ---------- seznam ----------

    private fun json(p: VZamku) =
        JSONObject().put("id", p.id).put("cesta", p.cesta).put("velikost", p.velikost).put("zmeneno", p.zmeneno).put("orig", p.orig)

    private fun zJson(o: JSONObject): VZamku {
        val c = o.getString("cesta")
        if (c.isEmpty() || c.split('/').any { it.isEmpty() || it == "." || it == ".." }) throw IOException("Neplatné jméno v zámku")
        return VZamku(o.getString("id"), c, o.getLong("velikost"), o.getLong("zmeneno"), if (o.has("orig")) o.getString("orig") else c)
    }

    private fun rozlustiIndex(b: ByteArray): List<VZamku> {
        val a = JSONArray(String(Krypto.desifrovatBajty(b, klic)))
        return (0 until a.length()).map { zJson(a.getJSONObject(it)) }
    }

    @Synchronized
    fun nactiIndex() {
        polozky = if (sklad.existuje(INDEX)) {
            // Výpadek spojení (chyba čtení) vyletí ven; obnova jen když je poškozený samotný obsah.
            // Přečte se až dvakrát, ať obnovu nespustí jen useknutý přenos.
            fun zkus() = sklad.cti(INDEX).use { it.readBytes() }.let { b -> runCatching { rozlustiIndex(b) }.getOrNull() }
            zkus() ?: zkus() ?: obnovIndex()
        } else obnovIndex()
    }

    /** Seznam chybí nebo je poškozený: jména se poskládají znovu z hlaviček zašifrovaných souborů. */
    private fun obnovIndex(): List<VZamku> {
        val slozky = runCatching { rozlustiIndex(sklad.cti(INDEX_ZAL).use { it.readBytes() }).filter { it.slozka } }.getOrDefault(emptyList())
        val nove = ArrayList<VZamku>()
        for (p in data()) {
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
        // Když se zrovna zapisovat nedá (pracuje jiné zařízení, plný disk), složka se musí otevřít i tak.
        if (hloubka > 0) zapisIndex(vysl) else runCatching { prace { zapisIndex(vysl) } }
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
    private fun zasifruj(cesta: String, orig: String, delka: Long, zmeneno: Long, otevri: () -> InputStream, pricti: (Long) -> Unit): VZamku {
        val id = UUID.randomUUID().toString()
        val cil = "$DATA/$id"
        sklad.mkdir(DATA)
        try {
            val hlava = json(VZamku(id, cesta, delka, zmeneno, orig)).toString().toByteArray()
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
            return VZamku(id, cesta, n, zmeneno, orig)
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

    /** Soubory, u kterých kontrola ukázala, že se od zašifrované kopie liší (změnily se až po zašifrování). */
    private val ruzne = HashSet<String>()

    /** Nezašifrovaný soubor, který vypadá jako originál něčeho v zámku. Jistotu dá až porovnání obsahu. */
    private fun kopieV(l: List<VZamku>): (VolnySoubor) -> VZamku? {
        val podle = HashMap<String, VZamku>()
        for (p in l) if (!p.slozka) { podle.putIfAbsent(p.cesta, p) }
        for (p in l) if (!p.slozka && p.orig.isNotEmpty()) podle[p.orig] = p
        return { s ->
            podle[s.cesta]?.takeIf { it.velikost == s.velikost && it.zmeneno / 1000 == s.zmeneno / 1000 && s.cesta !in ruzne }
        }
    }

    /** Po přerušeném rušení zámku už složka s daty nemusí existovat. */
    private fun data() = if (sklad.existuje(DATA)) sklad.seznam(DATA) else emptyList()

    private fun idSirotku(): List<PolSkladu> {
        val zname = polozky.mapTo(HashSet()) { it.id }
        return data().filter { it.jmeno !in zname }
    }

    @Synchronized
    fun stav(): StavZamku {
        val v = projdiVolne().soubory
        val kopie = kopieV(polozky)
        val o = v.count { kopie(it) != null }
        return StavZamku(v.size - o, o, idSirotku().size, ciziPrace())
    }

    /** Provede práci soubor po souboru. Vadný soubor přeskočí, při ztrátě spojení nebo třech chybách za sebou skončí. */
    private inner class PoJednom(private val krok: Krok) {
        private var preruseno: Throwable? = null
        private var vRade = 0
        val chyby = ArrayList<String>()
        var hotovo = 0
        fun krok(h: Long, c: Long) = try { krok.invoke(h, c) } catch (e: Throwable) { preruseno = e; throw e }
        fun proved(jmeno: String, prace: () -> Unit) {
            try {
                prace()
                hotovo++
                vRade = 0
            } catch (e: Exception) {
                if (preruseno != null || ++vRade >= 3 || runCatching { sklad.existuje(SLOZKA) }.getOrDefault(false) != true) throw e
                chyby += "$jmeno: ${e.message ?: e.javaClass.simpleName}"
            }
        }
        fun vysledek() = Vysledek(hotovo, chyby)
    }

    /** Zašifruje, co ve složce leží nezašifrované. Originály NEMAŽE, to dělá až [smazOriginaly]. */
    @Synchronized
    fun zasifrujVolne(krok: Krok): Vysledek = prace { zasifrujVolneUvnitr(krok) }

    private fun zasifrujVolneUvnitr(krok: Krok): Vysledek {
        nactiIndex()
        val v = projdiVolne()
        val kopie = kopieV(polozky)
        val kZasifrovani = v.soubory.filter { kopie(it) == null }
        val celkem = (kZasifrovani.sumOf { it.velikost } * 2).coerceAtLeast(1)
        var hotovo = 0L
        val davka = ArrayList<VZamku>()
        fun uloz() {
            if (davka.isEmpty()) return
            zmenIndex { l -> pridejBezKolize(l, davka) }
            davka.clear()
        }
        // Volné jméno se vybírá předem, aby v hlavičce souboru bylo totéž co v seznamu.
        val jmena = polozky.mapTo(HashSet()) { it.cesta }
        val pj = PoJednom(krok)
        try {
            for (s in kZasifrovani) {
                pj.krok(hotovo, celkem)
                val cesta = volnaCesta(s.cesta) { it in jmena }
                val pred = hotovo
                pj.proved(s.cesta) {
                    davka += zasifruj(cesta, s.cesta, s.velikost, s.zmeneno, { sklad.cti(s.cesta) }) { hotovo += it; pj.krok(hotovo, celkem) }
                    jmena += cesta
                    ruzne -= s.cesta
                }
                hotovo = pred + 2 * s.velikost
                if (davka.size >= DAVKA_KUSU || davka.sumOf { it.velikost } >= DAVKA_BAJTU) uloz()
            }
        } finally {
            // Po přerušení uložit aspoň to, co už je ověřené; při dalším spuštění se pokračuje zbytkem.
            uloz()
        }
        val prazdne = v.prazdne.filter { p -> polozky.none { it.cesta == p || it.cesta.startsWith("$p/") } }
        if (prazdne.isNotEmpty()) zmenIndex { l -> l + prazdne.map { VZamku("", it, 0, 0) } }
        return pj.vysledek()
    }

    private fun otiskSouboru(cesta: String, pricti: (Long) -> Unit): Pair<Long, ByteArray> {
        val h = Hash()
        val n = sklad.cti(cesta).use { v -> Pocitadlo(v, pricti).also { it.copyTo(h, 1 shl 16) }.n }
        return n to h.d.digest()
    }

    /**
     * Smaže originály, ale až když: úložiště potvrdilo zápis na disk, soubor je v čerstvě načteném seznamu
     * a originál i zašifrovaná kopie se znovu přečetly celé a jsou shodné.
     */
    @Synchronized
    fun smazOriginaly(krok: Krok): Vysledek = prace { smazOriginalyUvnitr(krok) }

    private fun smazOriginalyUvnitr(krok: Krok): Vysledek {
        trvale(sklad)
        if (klice(sklad).isEmpty()) throw IOException("Ve složce chybí klíč, originály nechávám")
        nactiIndex()
        val v = projdiVolne()
        val kopie = kopieV(polozky)
        val dvojice = v.soubory.mapNotNull { s -> kopie(s)?.let { s to it } }
        val celkem = (dvojice.sumOf { it.first.velikost } * 2).coerceAtLeast(1)
        var hotovo = 0L
        val pj = PoJednom(krok)
        for ((s, p) in dvojice) {
            pj.krok(hotovo, celkem)
            val pred = hotovo
            pj.proved(s.cesta) {
                val (n, h) = otiskSouboru(s.cesta) { hotovo += it; pj.krok(hotovo, celkem) }
                val h2 = Hash()
                desifrujDo(p, h2) { hotovo += it; pj.krok(hotovo, celkem) }
                if (n != p.velikost || !h.contentEquals(h2.d.digest())) {
                    ruzne += s.cesta
                    throw IOException("od zašifrování se změnil, nechávám ho")
                }
                sklad.smaz(s.cesta)
            }
            hotovo = pred + 2 * s.velikost
        }
        val znamePrazdne = polozky.filter { it.slozka }.mapTo(HashSet()) { it.cesta }
        v.slozky.sortedByDescending { it.length }.forEach { c ->
            if ((c in znamePrazdne || polozky.any { it.cesta.startsWith("$c/") }) && sklad.seznam(c).isEmpty()) sklad.smazSlozku(c)
        }
        return pj.vysledek()
    }

    /**
     * Zašifrované soubory, které nejsou v seznamu (souběh dvou telefonů, přerušení), celé zkontroluje a vrátí do seznamu.
     * Nečitelné zbytky odloží stranou, nemaže je.
     */
    @Synchronized
    fun pripojSirotky(krok: Krok): Vysledek = prace { pripojSirotkyUvnitr(krok) }

    private fun pripojSirotkyUvnitr(krok: Krok): Vysledek {
        nactiIndex()
        val sir = idSirotku()
        val celkem = sir.sumOf { it.velikost }.coerceAtLeast(1)
        var hotovo = 0L
        val pj = PoJednom(krok)
        val nove = ArrayList<VZamku>()
        for (s in sir) pj.proved(s.jmeno) {
            val h = Hash()
            val m = MetaVystup(s.jmeno, h)
            val cesta = "$DATA/${s.jmeno}"
            var chybaCteni = false
            val chyba = sklad.cti(cesta).use { v ->
                val hlidac = object : FilterInputStream(v) {
                    override fun read() = try { super.read() } catch (e: IOException) { chybaCteni = true; throw e }
                    override fun read(b: ByteArray, off: Int, len: Int) =
                        try { super.read(b, off, len) } catch (e: IOException) { chybaCteni = true; throw e }
                }
                val p = Pocitadlo(hlidac) { hotovo += it; pj.krok(hotovo, celkem) }
                runCatching { Krypto.desifrovat(p, m, klic) }.exceptionOrNull()?.also {
                    pj.krok(hotovo, celkem)
                    if (chybaCteni || (it is java.io.EOFException && p.n < s.velikost)) throw it
                }
            }
            val meta = m.meta
            if (chyba != null || meta == null) {
                sklad.mkdir(POSKOZENE)
                sklad.prejmenuj(cesta, "$POSKOZENE/${s.jmeno}")
                throw IOException("nedokončený nebo poškozený zbytek, odložen do $POSKOZENE")
            }
            val p = zJson(meta).copy(velikost = m.delka)
            val otisk = h.d.digest()
            val stejny = (polozky + nove).filter { it.orig == p.orig && it.cesta.substringBeforeLast('/', "") == p.cesta.substringBeforeLast('/', "") && it.velikost == p.velikost }.any {
                val x = Hash()
                runCatching { desifrujDo(it, x) }.isSuccess && x.d.digest().contentEquals(otisk)
            }
            if (stejny) sklad.smaz(cesta) else nove += p
        }
        if (nove.isNotEmpty()) zmenIndex { l -> pridejBezKolize(l, nove.filter { n -> l.none { it.id == n.id } }) }
        return pj.vysledek()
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
    fun pridej(cesta: String, delka: Long, otevri: () -> InputStream, pricti: (Long) -> Unit) = prace {
        nactiIndex()
        val p = zasifruj(volnaCesta(cesta) { c -> polozky.any { it.cesta == c } }, "", delka, System.currentTimeMillis(), otevri, pricti)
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
    fun smaz(vyber: Collection<VZamku>) = prace {
        val pryc = vyber.mapTo(HashSet()) { it.id to it.cesta }
        zmenIndex { l -> l.filter { (it.id to it.cesta) !in pryc } }
        vyber.filter { !it.slozka }.forEach { runCatching { sklad.smaz("$DATA/${it.id}") } }
    }

    /**
     * Všechno dešifruje zpátky na původní místa. Zašifrovaná data odstraní až úplně nakonec a jen tehdy,
     * když jsou všechny soubory obnovené, znovu přečtené a zapsané na disku. Jinak zámek zůstane.
     */
    @Synchronized
    fun zrus(krok: Krok): Vysledek = prace { zrusUvnitr(krok) }

    private fun zrusUvnitr(krok: Krok): Vysledek {
        nactiIndex()
        if (idSirotku().isNotEmpty()) pripojSirotky(krok)
        val celkem = (polozky.sumOf { it.velikost } * 2).coerceAtLeast(1)
        var hotovo = 0L
        val pj = PoJednom(krok)
        fun mkdirs(c: String) {
            if (c.isEmpty() || sklad.existuje(c)) return
            mkdirs(c.substringBeforeLast('/', ""))
            sklad.mkdir(c)
        }
        val pouzite = HashSet<String>()
        for (p in polozky) {
            pj.krok(hotovo, celkem)
            val pred = hotovo
            pj.proved(p.cesta) {
                if (p.slozka) { mkdirs(p.cesta); return@proved }
                mkdirs(p.cesta.substringBeforeLast('/', ""))
                val tmp = "$SLOZKA/obnova.tmp"
                val h = Hash()
                sklad.pis(tmp).use { o ->
                    desifrujDo(p, object : OutputStream() {
                        override fun write(b: Int) { o.write(b); h.write(b) }
                        override fun write(b: ByteArray, off: Int, len: Int) { o.write(b, off, len); h.write(b, off, len) }
                        override fun flush() = o.flush()
                    }) { hotovo += it; pj.krok(hotovo, celkem) }
                }
                val otisk = h.d.digest()
                val (n, zpet) = otiskSouboru(tmp) { hotovo += it; pj.krok(hotovo, celkem) }
                if (n != p.velikost || !zpet.contentEquals(otisk)) throw IOException("kontrola obnoveného souboru neprošla")
                // Stejný soubor už na místě je (originál nebo přerušené rušení)? Pak se nedělá druhá kopie. Jiný se nepřepíše.
                var uzTam = false
                val cil = volnaCesta(p.cesta) { c ->
                    if (c in pouzite) true
                    else if (!sklad.existuje(c)) false
                    else if (otiskSouboru(c) {}.second.contentEquals(otisk)) { uzTam = true; false }
                    else true
                }
                if (uzTam) sklad.smaz(tmp)
                else {
                    sklad.prejmenuj(tmp, cil)
                    if (p.zmeneno > 0) runCatching { sklad.nastavCas(cil, p.zmeneno) }
                }
                pouzite += cil
            }
            hotovo = pred + 2 * p.velikost
        }
        if (pj.chyby.isNotEmpty()) return pj.vysledek()
        trvale(sklad)
        // Seznam pryč jako první: po přerušení se poskládá z toho, co ještě zbylo. Klíč až poslední.
        for (c in listOf(STRANKA, "$INDEX.tmp", INDEX_ZAL, INDEX)) if (sklad.existuje(c)) sklad.smaz(c)
        for (d in listOf(DATA, POSKOZENE)) if (sklad.existuje(d)) {
            sklad.seznam(d).forEach { sklad.smaz("$d/${it.jmeno}") }
            sklad.smazSlozku(d)
        }
        val zbytek = sklad.seznam(SLOZKA).map { "$SLOZKA/${it.jmeno}" }
        (zbytek.filter { it != KLIC && it != PRACE } + zbytek.filter { it == KLIC }).forEach { sklad.smaz(it) }
        uvolni()
        sklad.smazSlozku(SLOZKA)
        return pj.vysledek()
    }
}
