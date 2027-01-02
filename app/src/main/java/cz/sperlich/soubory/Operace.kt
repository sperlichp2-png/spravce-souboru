package cz.sperlich.soubory

import android.content.Context
import android.media.MediaScannerConnection
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/** Hláška už je napsaná pro uživatele, nic se k ní nepřidává. */
class ChybaProCloveka(text: String) : IOException(text)

class Zruseno : Exception("Zrušeno")

/** Ukazatel průběhu dlouhých operací. Přenos na pozadí má vlastní, pozná se podle vlákna, ve kterém běží. */
object Prubeh {
    val vlakno = ThreadLocal<Prenos?>()
    var aktivni by mutableStateOf(false)
    private var textOkna by mutableStateOf("")
    private var podilOkna by mutableFloatStateOf(-1f)
    @Volatile private var zrusenoOkno = false

    var text: String
        get() = vlakno.get()?.text ?: textOkna
        set(v) { vlakno.get()?.let { it.text = v } ?: run { textOkna = v } }
    var podil: Float
        get() = vlakno.get()?.podil ?: podilOkna
        set(v) { vlakno.get()?.let { it.podil = v } ?: run { podilOkna = v } }
    var zruseno: Boolean
        get() = vlakno.get()?.zruseno ?: zrusenoOkno
        set(v) { vlakno.get()?.let { it.zruseno = v } ?: run { zrusenoOkno = v } }

    fun krok(hotovo: Long, celkem: Long) {
        if (zruseno) throw Zruseno()
        podil = if (celkem > 0) (hotovo.toFloat() / celkem).coerceIn(0f, 1f) else -1f
        if (vlakno.get() != null) App.ja?.let { Prenosy.pokrok(it) }
    }
}

suspend fun <T> sPrubehem(ctx: Context, text: String, blok: suspend () -> T): T? {
    Prubeh.text = text
    Prubeh.podil = -1f
    Prubeh.zruseno = false
    Prubeh.aktivni = true
    return try {
        withContext(Dispatchers.IO) { blok() }
    } catch (e: Zruseno) {
        zprava(ctx, "Zrušeno")
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        zprava(ctx, chybaText(e))
        null
    } finally {
        Prubeh.aktivni = false
    }
}

fun chybaText(e: Throwable): String {
    val m = e.message ?: e.javaClass.simpleName
    return when {
        e is ChybaProCloveka -> m
        m.contains("Auth fail", true) || m.contains("Auth cancel", true) || m.contains("authentication failures", true) -> "Špatné jméno nebo heslo k NAS"
        e is NeznamyServer -> m
        m.contains("HostKey has been changed", true) || m.contains("reject HostKey", true) ->
            "Server se hlásí jiným klíčem než dřív, může to být podvrh. Pokud jsi NAS přeinstaloval, dej v úpravě připojení „Zapomenout klíč serveru“."
        m.contains("UnknownHost", true) || e is java.net.UnknownHostException -> "Server nenalezen – zkontroluj adresu"
        m.contains("EHOSTUNREACH", true) || m.contains("ENETUNREACH", true) || m.contains("No route", true) || m.contains("unreachable", true) ->
            "NAS není v téhle síti vidět – jsi na domácí Wi-Fi a je zapnutý?"
        m.contains("End of IO", true) || m.contains("Connection reset", true) || m.contains("closed by foreign host", true) || m.contains("Too many", true) || m.contains("Not allowed", true) ->
            "NAS spojení zavřel. Pokud se to opakuje, dej „Zjistit příčinu“."
        m.contains("session is down", true) || m.contains("Pipe closed", true) || m.contains("Broken pipe", true) || m.contains("connection abort", true) || m.contains("channel is not opened", true) ->
            "Spojení s NAS se přerušilo, zkus to znovu"
        m.contains("ENOSPC", true) || m.contains("No space left", true) -> "Není dost volného místa"
        m.contains("timeout", true) || m.contains("timed out", true) -> "NAS neodpovídá – jsi na domácí Wi-Fi?"
        m.contains("Connection refused", true) -> "NAS odmítl spojení – běží na něm SSH/SFTP?"
        m.contains("Permission denied", true) -> "Nemáš oprávnění"
        else -> "Chyba: $m"
    }
}

sealed class Polozka {
    abstract val jmeno: String

    data class Lok(val f: File) : Polozka() {
        override val jmeno get() = f.name
    }

    /** Soubor poslaný z jiné aplikace přes Sdílet. */
    data class Uri(val uri: android.net.Uri, override val jmeno: String, val delka: Long) : Polozka()

    data class Vzd(val pripojeniId: String, val cesta: String, val slozka: Boolean) : Polozka() {
        override val jmeno get() = cesta.trimEnd('/').substringAfterLast('/')
    }
}

object Schranka {
    var polozky by mutableStateOf<List<Polozka>>(emptyList())
        private set
    var vyjmout by mutableStateOf(false)
        private set

    fun nastav(p: List<Polozka>, vyjmout: Boolean) {
        polozky = p
        this.vyjmout = vyjmout
    }

    fun vycistit() { polozky = emptyList() }

    /** Soubory přišly z jiné aplikace přes Sdílet a čekají na uložení. */
    val ukladam get() = polozky.any { it is Polozka.Uri }
    val sloveso get() = if (ukladam) "Ukládáš" else if (vyjmout) "Přesouváš" else "Kopíruješ"
    val popis get() = popis(polozky)
    fun popis(l: List<Polozka>) = if (l.size == 1) l[0].jmeno else polozek(l.size)
}

object Soubory {

    fun volneJmeno(dir: File, jmeno: String): File {
        var f = File(dir, jmeno)
        if (!f.exists()) return f
        val tecka = jmeno.lastIndexOf('.')
        val zaklad = if (tecka > 0) jmeno.substring(0, tecka) else jmeno
        val pripona = if (tecka > 0) jmeno.substring(tecka) else ""
        var i = 1
        while (true) {
            f = File(dir, "$zaklad ($i)$pripona")
            if (!f.exists()) return f
            i++
        }
    }

    fun velikostStromu(f: File): Long =
        if (f.isDirectory) f.walkTopDown().filter { it.isFile }.sumOf { it.length() } else f.length()

    fun kopirovat(ctx: Context, zdroje: List<File>, cil: File, presun: Boolean, kolize: Kolize = Kolize.OBA) {
        val celkem = zdroje.sumOf { velikostStromu(it) }.coerceAtLeast(1)
        var hotovo = 0L
        val zmenene = ArrayList<File>()
        val cilSvazek = Uloziste.svazekPro(ctx, cil)?.cesta
        for (z in zdroje) {
            if (cil.absolutePath == z.absolutePath || cil.absolutePath.startsWith(z.absolutePath + "/")) {
                throw IOException("Složku nejde kopírovat do sebe sama")
            }
            if (presun && z.parentFile?.absolutePath == cil.absolutePath) continue
            var c = File(cil, z.name)
            if (c.exists() && c.absolutePath != z.absolutePath) when (kolize) {
                Kolize.OBA -> {}
                Kolize.PRESKOCIT -> { hotovo += velikostStromu(z); continue }
                // Přepsaný soubor se neztratí, čeká v koši.
                Kolize.NAHRADIT -> {
                    if (z.absolutePath.startsWith(c.absolutePath + "/")) throw IOException("„${z.name}“ leží uvnitř toho, co by se nahradilo")
                    Kos.vyhodit(ctx, listOf(c), prubeh = false)
                }
            }
            if (c.exists()) c = volneJmeno(cil, z.name)
            if (presun && cilSvazek != null && Uloziste.svazekPro(ctx, z)?.cesta == cilSvazek && z.renameTo(c)) {
                hotovo += velikostStromu(c)
                Prubeh.krok(hotovo, celkem)
                zmenene += z; zmenene += c
                continue
            }
            val tmp = Rozpracovane.nove(ctx, cil)
            try {
                Prubeh.text = (if (presun) "Přesouvám " else "Kopíruji ") + z.name
                kopirujStrom(z, tmp, overit = presun) { n -> hotovo += n; Prubeh.krok(hotovo, celkem) }
                c = Rozpracovane.hotovo(ctx, tmp, c)
            } catch (e: Exception) {
                Rozpracovane.zahod(ctx, tmp)
                throw e
            }
            if (presun) {
                if (!z.deleteRecursively()) throw IOException("${z.name} je zkopírovaný, ale originál nešel celý smazat")
                zmenene += z
            }
            zmenene += c
        }
        ohlasit(ctx, zmenene)
    }

    /** overit = přečíst kopii zpátky a porovnat; dělá se před smazáním originálu při přesunu na jiné úložiště. */
    private fun kopirujStrom(z: File, c: File, overit: Boolean, pricti: (Long) -> Unit) {
        if (z.isDirectory) {
            if (!c.mkdirs() && !c.isDirectory) throw IOException("Nelze vytvořit složku ${c.name}")
            (z.listFiles() ?: throw IOException("Složku ${z.name} nejde přečíst")).forEach { kopirujStrom(it, File(c, it.name), overit, pricti) }
        } else {
            val md = if (overit) java.security.MessageDigest.getInstance("SHA-256") else null
            z.inputStream().use { i ->
                c.outputStream().use { o ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = i.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        md?.update(buf, 0, n)
                        pricti(n.toLong())
                    }
                    o.fd.sync()
                }
            }
            if (c.length() != z.length()) throw IOException("${z.name} se nezkopíroval celý")
            if (md != null && hex(md.digest()) != otiskSouboru(c) { pricti(0) }) throw IOException("Kontrola kopie ${z.name} neprošla")
            c.setLastModified(z.lastModified())
        }
    }

    fun ulozSdilene(ctx: Context, sez: List<Polozka.Uri>, cil: File) {
        val celkem = sez.sumOf { it.delka.coerceAtLeast(0) }
        var hotovo = 0L
        val nove = ArrayList<File>()
        for (p in sez) {
            var c = volneJmeno(cil, bezpecneSdileneJmeno(p.jmeno))
            val tmp = Rozpracovane.nove(ctx, cil)
            try {
                (ctx.contentResolver.openInputStream(p.uri) ?: throw IOException("${p.jmeno} už nejde otevřít, sdílej ho znovu")).use { i ->
                    java.io.FileOutputStream(tmp).use { o ->
                        val buf = ByteArray(128 * 1024)
                        while (true) {
                            val n = i.read(buf)
                            if (n < 0) break
                            o.write(buf, 0, n)
                            hotovo += n
                            Prubeh.krok(hotovo, celkem)
                        }
                        o.fd.sync()
                    }
                }
                c = Rozpracovane.hotovo(ctx, tmp, c)
            } catch (e: Exception) {
                Rozpracovane.zahod(ctx, tmp)
                throw e
            }
            nove += c
        }
        ohlasit(ctx, nove)
    }

    private fun likeEscape(s: String) = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    /** Dá vědět galerii a ostatním aplikacím, že se soubory změnily. */
    fun ohlasit(ctx: Context, cesty: Collection<File>) {
        val seznam = ArrayList<String>()
        for (f in cesty) {
            if (f.exists()) {
                if (f.isDirectory) f.walkTopDown().filter { it.isFile }.take(5000).forEach { seznam += it.absolutePath }
                else seznam += f.absolutePath
            } else {
                Nahledy.zapomen(f)
                seznam += f.absolutePath
                try {
                    ctx.contentResolver.delete(
                        MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
                        MediaStore.MediaColumns.DATA + " LIKE ? ESCAPE '\\'",
                        arrayOf(likeEscape(f.absolutePath) + "/%")
                    )
                } catch (_: Exception) {
                }
            }
        }
        if (seznam.isNotEmpty()) MediaScannerConnection.scanFile(ctx, seznam.toTypedArray(), null, null)
    }
}

/** Co s cílem, který už existuje. */
enum class Kolize { OBA, PRESKOCIT, NAHRADIT }

data class VKosi(
    val id: String, val jmeno: String, val puvodni: String, val smazano: Long,
    val velikost: Long, val slozka: Boolean, val kos: File
) {
    val soubor get() = File(kos, id)
}

/** Koš: na každém úložišti skrytá složka, smazané věci se do ní jen přesunou. */
object Kos {
    private const val SLOZKA = ".Kos_Spravce"
    private val zamek = Any()

    private fun kosPro(ctx: Context, f: File): File? {
        val sv = Uloziste.svazekPro(ctx, f) ?: return null
        return File(sv.cesta, SLOZKA).apply {
            if (!exists()) {
                mkdirs()
                File(this, ".nomedia").createNewFile()
            }
        }
    }

    private fun nacti(kos: File): JSONArray {
        val f = File(kos, "index.json")
        if (!f.exists()) return JSONArray()
        return runCatching { JSONArray(f.readText()) }.getOrElse {
            // Poškozený seznam si necháme; soubory bez záznamu se v koši ukážou i tak.
            f.renameTo(File(kos, "index-poskozeny-${System.currentTimeMillis()}.json"))
            JSONArray()
        }
    }

    private fun uloz(kos: File, a: JSONArray) {
        val tmp = File(kos, "index.json.tmp")
        java.io.FileOutputStream(tmp).use { it.write(a.toString().toByteArray()); it.fd.sync() }
        if (!tmp.renameTo(File(kos, "index.json"))) throw IOException("Seznam koše nejde uložit")
    }

    /** Přesune do koše a vrátí záznamy, aby šlo mazání vzít zpět. Natrvalo tahle funkce nikdy nic nesmaže. */
    fun vyhodit(ctx: Context, soubory: List<File>, prubeh: Boolean = true): List<VKosi> {
        val zmenene = ArrayList<File>()
        val vysl = ArrayList<VKosi>()
        synchronized(zamek) {
            for ((i, f) in soubory.withIndex()) {
                if (prubeh) Prubeh.krok(i.toLong(), soubory.size.toLong())
                val kos = kosPro(ctx, f) ?: throw IOException("${f.name} neleží na úložišti s košem, nemažu ho")
                if ((f.absolutePath + "/").startsWith(kos.absolutePath + "/")) throw IOException("Tohle už v koši je")
                if (kos.absolutePath.startsWith(f.absolutePath + "/")) throw IOException("Celé úložiště do koše dát nejde")
                val id = UUID.randomUUID().toString()
                val vel = Soubory.velikostStromu(f)
                val slozka = f.isDirectory
                val p = VKosi(id, f.name, f.absolutePath, System.currentTimeMillis(), vel, slozka, kos)
                // Nejdřív záznam, pak přesun: po výpadku by jinak zůstal soubor beze jména.
                val a = nacti(kos)
                a.put(
                    JSONObject().put("id", id).put("jmeno", p.jmeno).put("puvodni", p.puvodni)
                        .put("smazano", p.smazano).put("velikost", vel).put("slozka", slozka)
                )
                uloz(kos, a)
                if (!f.renameTo(p.soubor)) {
                    odebratZaznam(p)
                    throw IOException("Nepodařilo se přesunout ${f.name} do koše")
                }
                zmenene += f
                vysl += p
            }
        }
        Soubory.ohlasit(ctx, zmenene)
        return vysl
    }

    fun seznam(ctx: Context): List<VKosi> {
        val out = ArrayList<VKosi>()
        for (sv in Uloziste.svazky(ctx)) {
            val kos = File(sv.cesta, SLOZKA)
            if (!kos.isDirectory) continue
            val a = nacti(kos)
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val p = VKosi(
                    o.getString("id"), o.getString("jmeno"), o.getString("puvodni"), o.getLong("smazano"),
                    o.optLong("velikost"), o.optBoolean("slozka"), kos
                )
                if (p.soubor.exists()) out += p
            }
            val zname = out.mapTo(HashSet()) { it.id }
            kos.listFiles()?.filter { !it.name.startsWith("index") && it.name != ".nomedia" && it.name !in zname }?.forEach {
                out += VKosi(
                    it.name, "Bez názvu ${it.name.take(8)}", File(Uloziste.stazene(), "Z koše/${it.name}").absolutePath,
                    it.lastModified(), Soubory.velikostStromu(it), it.isDirectory, kos
                )
            }
        }
        return out.sortedByDescending { it.smazano }
    }

    fun velikost(ctx: Context) = seznam(ctx).sumOf { it.velikost }

    private fun odebratZaznam(p: VKosi) {
        val a = nacti(p.kos)
        val n = JSONArray()
        for (i in 0 until a.length()) if (a.getJSONObject(i).getString("id") != p.id) n.put(a.getJSONObject(i))
        uloz(p.kos, n)
    }

    fun obnovit(ctx: Context, polozky: List<VKosi>) {
        val zmenene = ArrayList<File>()
        synchronized(zamek) {
            for (p in polozky) {
                var cil = File(p.puvodni)
                cil.parentFile?.mkdirs()
                if (cil.exists()) cil = Soubory.volneJmeno(cil.parentFile!!, cil.name)
                if (!p.soubor.renameTo(cil)) throw IOException("Nepodařilo se obnovit ${p.jmeno}")
                odebratZaznam(p)
                zmenene += cil
            }
        }
        Soubory.ohlasit(ctx, zmenene)
    }

    fun smazat(polozky: List<VKosi>) {
        synchronized(zamek) {
            for ((i, p) in polozky.withIndex()) {
                Prubeh.krok(i.toLong(), polozky.size.toLong())
                if (!p.soubor.deleteRecursively()) throw IOException("${p.jmeno} nejde celé smazat")
                odebratZaznam(p)
            }
        }
    }
}

/** Vloží obsah schránky do místní složky (z telefonu i z NAS). */
suspend fun vlozitDo(ctx: Context, cil: File, kolize: Kolize = Kolize.OBA): Boolean {
    val pol = Schranka.polozky
    val presun = Schranka.vyjmout
    val lok = pol.filterIsInstance<Polozka.Lok>().map { it.f }
    val vzd = pol.filterIsInstance<Polozka.Vzd>()
    // Od téhle chvíle to dělá přenos na pozadí, schránka je volná pro další práci.
    Schranka.vycistit()
    val co = Schranka.popis(pol)
    val ok = Prenosy.proved(ctx, (if (presun) "Přesouvám " else "Kopíruji ") + co) {
        if (lok.isNotEmpty()) Soubory.kopirovat(ctx, lok, cil, presun, kolize)
        pol.filterIsInstance<Polozka.Uri>().takeIf { it.isNotEmpty() }?.let { Soubory.ulozSdilene(ctx, it, cil) }
        vzd.groupBy { it.pripojeniId }.forEach { (id, seznam) ->
            val p = PripojeniUloziste.najdi(id) ?: throw IOException("Připojení k NAS už neexistuje")
            val nove = Nas.stahnout(ctx, p, seznam.map { it.cesta to it.slozka }, cil)
            Soubory.ohlasit(ctx, nove)
            if (presun) Nas.smazat(ctx, p, seznam.map { it.cesta to it.slozka })
        }
        true
    }
    if (vzd.isNotEmpty() && presun) Zmeny.nahlasNas()
    if (ok == true) Prenosy.oznam(ctx, "Hotovo: $co je ve složce „${cil.name.ifEmpty { cil.path }}“") else vratSdilene(pol)
    return ok == true
}

/** Soubor z jiné aplikace by se po chybě musel sdílet znovu, proto zůstane připravený. */
private fun vratSdilene(pol: List<Polozka>) { if (pol.any { it is Polozka.Uri } && Schranka.polozky.isEmpty()) Schranka.nastav(pol, false) }

/** Vloží obsah schránky do složky na NAS. */
suspend fun vlozitNaNas(ctx: Context, p: Pripojeni, cilCesta: String, kolize: Kolize = Kolize.OBA, obsazeno: Set<String> = emptySet()): Boolean {
    fun tady(x: Polozka) = x is Polozka.Vzd && x.pripojeniId == p.id && Nas.rodic(x.cesta) == cilCesta.trimEnd('/').ifEmpty { "/" }
    val kolizni = Schranka.polozky.filter { it.jmeno in obsazeno && !tady(it) }
    val pol = if (kolize == Kolize.PRESKOCIT) Schranka.polozky - kolizni.toSet() else Schranka.polozky
    if (pol.isEmpty()) { Schranka.vycistit(); Oznameni.ukaz("Všechno už tu je, nic se nezměnilo"); return true }
    val presun = Schranka.vyjmout
    val lok = pol.filterIsInstance<Polozka.Lok>().map { it.f }
    val vzd = pol.filterIsInstance<Polozka.Vzd>()
    val cizi = pol.filterIsInstance<Polozka.Uri>()
    Schranka.vycistit()
    val co = Schranka.popis(pol)
    val ok = Prenosy.proved(ctx, (if (presun) "Přesouvám na NAS: " else "Kopíruji na NAS: ") + co) {
        // Nahrazované věci jdou napřed do koše na NAS. Když to nejde, nic se nepřepíše.
        if (kolize == Kolize.NAHRADIT && kolizni.isNotEmpty()) {
            val (_, neslo) = Nas.doKose(ctx, p, kolizni.map { Nas.spoj(cilCesta, it.jmeno) }.distinct())
            if (neslo.isNotEmpty()) throw ChybaProCloveka("„${neslo[0].substringAfterLast('/')}“ nejde na NAS dát do koše, proto se nic nenahradilo")
        }
        if (cizi.isNotEmpty()) {
            // Přes soukromou složku telefonu, ať se před nahráním ověří, že je soubor celý.
            val tmp = File(ctx.cacheDir, "nasdilene-${System.nanoTime()}").apply { mkdirs() }
            try {
                Soubory.ulozSdilene(ctx, cizi, tmp)
                Nas.nahrat(ctx, p, tmp.listFiles().orEmpty().toList(), cilCesta)
            } finally {
                tmp.deleteRecursively()
            }
        }
        if (lok.isNotEmpty()) {
            Nas.nahrat(ctx, p, lok, cilCesta)
            if (presun) Kos.vyhodit(ctx, lok)
        }
        vzd.groupBy { it.pripojeniId }.forEach { (id, sez) ->
            if (id == p.id && presun) Nas.presunout(ctx, p, sez.map { it.cesta }, cilCesta)
            else Nas.kopirovatVzdalene(
                ctx, PripojeniUloziste.najdi(id) ?: throw IOException("Připojení k NAS už neexistuje"),
                sez.map { it.cesta to it.slozka }, p, cilCesta, presun
            )
        }
        true
    }
    Zmeny.nahlasNas()
    if (ok == true) Prenosy.oznam(ctx, "Hotovo: $co je na NAS ve složce „${Nas.nazev(cilCesta.trimEnd('/').substringAfterLast('/')).ifEmpty { "/" }}“") else vratSdilene(pol)
    return ok == true
}
