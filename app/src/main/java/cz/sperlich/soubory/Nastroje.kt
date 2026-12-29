package cz.sperlich.soubory

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.Normalizer

/* Čisté funkce bez Androidu, testují se na počítači. */

fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }

fun otiskSouboru(f: File, algoritmus: String = "SHA-256", limit: Long = Long.MAX_VALUE, pricti: (Long) -> Unit = {}): String {
    val md = MessageDigest.getInstance(algoritmus)
    f.inputStream().use { i ->
        val buf = ByteArray(256 * 1024)
        var zbyva = limit
        while (zbyva > 0) {
            val n = i.read(buf, 0, minOf(buf.size.toLong(), zbyva).toInt())
            if (n < 0) break
            md.update(buf, 0, n)
            zbyva -= n
            pricti(n.toLong())
        }
    }
    return hex(md.digest())
}

/** Bez diakritiky a velikosti písmen, aby „kuchar“ našel „Kuchař“. */
fun prosty(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "").lowercase()

/** Přirozené řazení: foto2 před foto10. */
val PRIROZENE: Comparator<String> = Comparator { a, b ->
    val x = prosty(a)
    val y = prosty(b)
    var i = 0
    var j = 0
    while (i < x.length && j < y.length) {
        if (x[i].isDigit() && y[j].isDigit()) {
            var k = i; while (k < x.length && x[k].isDigit()) k++
            var l = j; while (l < y.length && y[l].isDigit()) l++
            val c1 = x.substring(i, k).trimStart('0')
            val c2 = y.substring(j, l).trimStart('0')
            if (c1.length != c2.length) return@Comparator c1.length - c2.length
            val r = c1.compareTo(c2)
            if (r != 0) return@Comparator r
            i = k; j = l
        } else {
            if (x[i] != y[j]) return@Comparator x[i].compareTo(y[j])
            i++; j++
        }
    }
    val r = (x.length - i) - (y.length - j)
    if (r != 0) r else a.compareTo(b)
}

/** null = jméno je v pořádku, jinak důvod. */
fun chybaJmena(j: String): String? = when {
    j.isBlank() -> "Zadej jméno"
    j == "." || j == ".." -> "Tohle jméno použít nejde"
    j.any { it in "/\\:*?\"<>|" || it < ' ' } -> "Jméno nesmí obsahovat / \\ : * ? \" < > |"
    j.toByteArray().size > 250 -> "Jméno je moc dlouhé"
    else -> null
}

/** Jméno souboru poslaného z jiné aplikace: může v něm být cokoli, i cesta. */
fun bezpecneSdileneJmeno(j: String): String {
    var s = j.substringAfterLast('/').substringAfterLast('\\').replace(Regex("""[:*?"<>|\p{Cntrl}]"""), "_").trim().trimStart('.')
    while (s.toByteArray().size > 200) s = s.drop(1)
    return s.ifBlank { "soubor" }
}

class Prejmenovani(val z: String, val na: String, val chyba: String?)

/** Hromadné přejmenování. Vzor zná {nazev}, {n} a {datum}; přípona se nemění. */
fun navrhPrejmenovani(
    soubory: List<Pair<String, String>>, existujici: Set<String>, vzor: String, najit: String, nahradit: String, od: Int
): List<Prejmenovani> {
    val mista = maxOf(2, (od + soubory.size - 1).toString().length)
    val nova = soubory.mapIndexed { i, (jmeno, datum) ->
        val t = jmeno.lastIndexOf('.')
        val zaklad = if (t > 0) jmeno.substring(0, t) else jmeno
        val pripona = if (t > 0) jmeno.substring(t) else ""
        val n = if (najit.isEmpty()) zaklad else zaklad.replace(najit, nahradit)
        // Jedním průchodem, aby se nerozbalovalo i to, co je v samotném názvu.
        Regex("""\{(nazev|n|datum)\}""").replace(vzor) {
            when (it.groupValues[1]) {
                "nazev" -> n
                "n" -> (od + i).toString().padStart(mista, '0')
                else -> datum
            }
        } + pripona
    }
    val stara = soubory.mapTo(HashSet()) { it.first.lowercase() }
    val kolikrat = nova.groupingBy { it.lowercase() }.eachCount()
    val obsazene = existujici.mapTo(HashSet()) { it.lowercase() }
    return soubory.mapIndexed { i, (jmeno, _) ->
        val n = nova[i]
        Prejmenovani(jmeno, n, chybaJmena(n) ?: when {
            kolikrat.getValue(n.lowercase()) > 1 -> "Dva soubory by se jmenovaly stejně"
            n.lowercase() in obsazene && n.lowercase() !in stara -> "Už existuje"
            else -> null
        })
    }
}

/** Provede přejmenování přes dočasná jména (kvůli prohození a→b, b→a). Při chybě vše vrátí. */
fun proved(dir: File, plan: List<Prejmenovani>) {
    val prace = plan.filter { it.z != it.na }
    if (prace.any { it.chyba != null }) throw IOException("Některá jména nejdou použít")
    val znacka = ".prejm-" + java.util.UUID.randomUUID().toString().take(8) + "-"
    val kroky = ArrayList<Pair<File, File>>()
    fun krok(z: File, na: File) {
        if (na.exists()) throw IOException("„${na.name}“ už existuje")
        if (!z.renameTo(na)) throw IOException("„${z.name}“ nejde přejmenovat")
        kroky += z to na
    }
    try {
        prace.forEachIndexed { i, p -> krok(File(dir, p.z), File(dir, "$znacka$i")) }
        prace.forEachIndexed { i, p -> krok(File(dir, "$znacka$i"), File(dir, p.na)) }
    } catch (e: Exception) {
        kroky.asReversed().forEach { (z, na) -> na.renameTo(z) }
        throw e
    }
}

/** Skupiny shodných souborů: nejdřív velikost, pak začátek, nakonec celý obsah. Nejstarší je první. */
fun duplicity(soubory: List<File>, krok: (Long, Long) -> Unit): List<List<File>> {
    val kandidati = soubory.groupBy { it.length() }.filter { it.key > 0 && it.value.size > 1 }
        .values.flatMap { l -> l.groupBy { runCatching { otiskSouboru(it, limit = 65536) }.getOrNull() }.filter { it.key != null && it.value.size > 1 }.values }
    val celkem = kandidati.sumOf { l -> l.sumOf { it.length() } }
    var hotovo = 0L
    krok(0, celkem)
    return kandidati.flatMap { l ->
        l.groupBy { f ->
            runCatching { otiskSouboru(f) { hotovo += it; krok(hotovo, celkem) } }.getOrElse { if (it is IOException) null else throw it }
        }.filter { it.key != null && it.value.size > 1 }.values.map { g -> g.sortedBy { it.lastModified() } }
    }.sortedByDescending { it[0].length() * (it.size - 1) }
}

class TextSouboru(val text: String, val kodovani: java.nio.charset.Charset, val bom: Boolean, val crlf: Boolean, val zmeneno: Long, val delka: Long)

/** Načte text: UTF-8, a když to není platné UTF-8, Windows-1250. */
fun nactiText(f: File, max: Long = 1L shl 20): TextSouboru {
    val delka = f.length()
    if (delka > max) throw IOException("Soubor je na úpravy moc velký")
    val zmeneno = f.lastModified()
    var b = f.readBytes()
    if (b.any { it == 0.toByte() }) throw IOException("Tohle není textový soubor")
    val bom = b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte()
    if (bom) b = b.copyOfRange(3, b.size)
    val kod = try {
        Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(b)); Charsets.UTF_8
    } catch (e: java.nio.charset.CharacterCodingException) {
        java.nio.charset.Charset.forName("windows-1250")
    }
    val t = String(b, kod)
    return TextSouboru(t.replace("\r\n", "\n"), kod, bom, "\r\n" in t, zmeneno, delka)
}

/** Uloží přes dočasný soubor, aby výpadek nenechal soubor napůl. */
fun ulozText(f: File, text: String, p: TextSouboru?) {
    if (p != null && f.exists() && (f.lastModified() != p.zmeneno || f.length() != p.delka)) {
        throw IOException("Soubor mezitím změnila jiná aplikace, neukládám. Zkopíruj si text a otevři ho znovu.")
    }
    val kod = p?.kodovani ?: Charsets.UTF_8
    val t = if (p?.crlf == true) text.replace("\n", "\r\n") else text
    if (!kod.newEncoder().canEncode(t)) throw IOException("Text obsahuje znaky, které kódování souboru (${kod.name()}) neumí")
    val tmp = File(f.parentFile, ".${f.name}.ukladam")
    try {
        java.io.FileOutputStream(tmp).use { o ->
            if (p?.bom == true) o.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
            o.write(t.toByteArray(kod))
            o.fd.sync()
        }
        if (!tmp.renameTo(f)) throw IOException("Soubor nejde uložit")
    } finally {
        tmp.delete()
    }
}
