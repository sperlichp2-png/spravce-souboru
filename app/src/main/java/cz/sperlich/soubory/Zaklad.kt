package cz.sperlich.soubory

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.MutableSharedFlow
import org.json.JSONArray
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class App : Application(), ImageLoaderFactory {
    companion object { @Volatile var ja: App? = null }

    override fun onCreate() {
        super.onCreate()
        ja = this
        Nastaveni.init(this)
        // Seznam se přečte hned, než by začal nový přenos.
        getSharedPreferences("rozpracovane", MODE_PRIVATE).getStringSet("l", emptySet()).orEmpty().toSet().let { l -> if (l.isNotEmpty()) Thread { runCatching { Rozpracovane.uklid(this, l) } }.start() }
        Nahledy.init(this)
        Thread { runCatching { Nahledy.uklid() } }.apply { priority = Thread.MIN_PRIORITY }.start()
        PripojeniUloziste.nacti(this)
        Zalohy.init(this)
        val p = getSharedPreferences("zamky", MODE_PRIVATE)
        Zamek.zarizeni = p.getString("zarizeni", null)
            ?: java.util.UUID.randomUUID().toString().also { p.edit().putString("zarizeni", it).commit() }
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components { add(VideoFrameDecoder.Factory()); add(NahledFetcher.Factory()) }
        .memoryCache { coil.memory.MemoryCache.Builder(this).maxSizePercent(0.3).build() }
        .build()
}

enum class Razeni(val popis: String) {
    NAZEV("Název"), DATUM("Datum (nejnovější)"), VELIKOST("Velikost (největší)")
}

enum class Vzhled(val popis: String) { SYSTEM("Podle telefonu"), SVETLY("Světlý"), TMAVY("Tmavý"), CERNY("Černý") }

/** Změna souborů, po které se mají obrazovky načíst znovu. */
object Zmeny {
    /** Mění se po každé úpravě na NAS, ať ji ukážou i ostatní otevřené obrazovky. */
    var nas by mutableIntStateOf(0)
        private set
    fun nahlasNas() { nas++ }
    var verze by mutableIntStateOf(0)
        private set
    fun nahlas() { verze++ }
}

/** Krátká zpráva dole, případně s tlačítkem (třeba Vrátit). */
object Oznameni {
    class Zprava(val text: String, val tlacitko: String?, val akce: () -> Unit)
    val tok = MutableSharedFlow<Zprava>(extraBufferCapacity = 8)
    fun ukaz(text: String, tlacitko: String? = null, akce: () -> Unit = {}) { tok.tryEmit(Zprava(text, tlacitko, akce)) }
}

/** Pro operace, které mají doběhnout, i když uživatel mezitím odejde z obrazovky. */
val AppScope = MainScope()

object Nastaveni {
    private lateinit var p: SharedPreferences
    private val _skryte = mutableStateOf(false)
    private val _razeni = mutableStateOf(Razeni.NAZEV)

    var skryte: Boolean
        get() = _skryte.value
        set(v) { _skryte.value = v; p.edit().putBoolean("skryte", v).apply() }

    var razeni: Razeni
        get() = _razeni.value
        set(v) { _razeni.value = v; p.edit().putString("razeni", v.name).apply() }

    private val _vzhled = mutableStateOf(Vzhled.SYSTEM)
    private val _tapeta = mutableStateOf(false)
    private val _mrizka = mutableStateOf(false)
    private val _oblibene = mutableStateOf<List<String>>(emptyList())

    var vzhled: Vzhled
        get() = _vzhled.value
        set(v) { _vzhled.value = v; p.edit().putString("vzhled", v.name).apply() }
    var tapeta: Boolean
        get() = _tapeta.value
        set(v) { _tapeta.value = v; p.edit().putBoolean("tapeta", v).apply() }
    var mrizka: Boolean
        get() = _mrizka.value
        set(v) { _mrizka.value = v; p.edit().putBoolean("mrizka", v).apply() }
    private val _alba = mutableStateOf(false)
    /** Galerie rozdělená do složek místo podle dní. */
    var alba: Boolean
        get() = _alba.value
        set(v) { _alba.value = v; p.edit().putBoolean("alba", v).apply() }
    val oblibene: List<String> get() = _oblibene.value

    /** Naposledy procházené složky, nejnovější první. */
    val posledni: List<String> get() = _posledni.value
    private val _posledni = mutableStateOf<List<String>>(emptyList())

    fun navstiveno(c: String) {
        if (posledni.firstOrNull() == c) return
        _posledni.value = (listOf(c) + (posledni - c)).take(40)
        ulozPosledni()
    }

    fun zapomenPosledni(c: String? = null) {
        _posledni.value = if (c == null) emptyList() else posledni - c
        ulozPosledni()
    }

    private fun ulozPosledni() { p.edit().putString("posledni", JSONArray(posledni).toString()).apply() }

    fun prepniOblibene(f: File) = prepniOblibene(f.absolutePath)

    fun prepniOblibene(c: String) {
        _oblibene.value = if (c in oblibene) oblibene - c else oblibene + c
        p.edit().putString("oblibene", JSONArray(oblibene).toString()).apply()
    }

    fun init(ctx: Context) {
        p = ctx.getSharedPreferences("nastaveni", Context.MODE_PRIVATE)
        _skryte.value = p.getBoolean("skryte", false)
        _razeni.value = runCatching { Razeni.valueOf(p.getString("razeni", "NAZEV")!!) }.getOrDefault(Razeni.NAZEV)
        _vzhled.value = runCatching { Vzhled.valueOf(p.getString("vzhled", "SYSTEM")!!) }.getOrDefault(Vzhled.SYSTEM)
        _tapeta.value = p.getBoolean("tapeta", false)
        _mrizka.value = p.getBoolean("mrizka", false)
        _alba.value = p.getBoolean("alba", false)
        _posledni.value = runCatching { JSONArray(p.getString("posledni", "[]")).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())
        _oblibene.value = runCatching { JSONArray(p.getString("oblibene", "[]")).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())
    }
}

enum class Druh { SLOZKA, OBRAZEK, VIDEO, AUDIO, DOKUMENT, APK, ARCHIV, JINE }

private val CS = Locale("cs", "CZ")

fun velikost(b: Long): String {
    if (b < 1024) return "$b B"
    val jednotky = arrayOf("kB", "MB", "GB", "TB")
    var v = b / 1024.0
    var i = 0
    while (v >= 1024 && i < jednotky.size - 1) { v /= 1024; i++ }
    return String.format(CS, if (v < 10) "%.1f %s" else "%.0f %s", v, jednotky[i])
}

fun datumText(ms: Long): String = SimpleDateFormat("d. M. yyyy  H:mm", CS).format(Date(ms))

fun denKlic(ms: Long): String = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()

fun denText(ms: Long): String {
    val dnes = Calendar.getInstance()
    val c = Calendar.getInstance().apply { timeInMillis = ms }
    fun stejny(a: Calendar, b: Calendar) =
        a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
    if (stejny(dnes, c)) return "Dnes"
    dnes.add(Calendar.DAY_OF_YEAR, -1)
    if (stejny(dnes, c)) return "Včera"
    return SimpleDateFormat("EEEE d. MMMM yyyy", CS).format(Date(ms)).replaceFirstChar { it.uppercase() }
}

fun pripona(jmeno: String) = jmeno.substringAfterLast('.', "").lowercase()

fun mimeJmena(jmeno: String): String =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(pripona(jmeno)) ?: "*/*"

private val DOKUMENTY = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "csv", "txt", "rtf", "md", "epub")
private val ARCHIVY = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz")

fun druhJmena(jmeno: String): Druh {
    val m = mimeJmena(jmeno)
    val e = pripona(jmeno)
    return when {
        m.startsWith("image/") -> Druh.OBRAZEK
        m.startsWith("video/") -> Druh.VIDEO
        m.startsWith("audio/") -> Druh.AUDIO
        e == "apk" -> Druh.APK
        e in ARCHIVY -> Druh.ARCHIV
        m.startsWith("text/") || e in DOKUMENTY -> Druh.DOKUMENT
        else -> Druh.JINE
    }
}

fun druhSouboru(f: File): Druh = if (f.isDirectory) Druh.SLOZKA else druhJmena(f.name)

private val TEXTY = setOf(
    "txt", "md", "json", "xml", "csv", "log", "ini", "conf", "cfg", "yml", "yaml", "srt", "sub", "html", "htm", "css", "js", "kt", "java",
    "py", "sh", "bat", "ps1", "properties", "gradle", "toml", "m3u", "nfo", "sql"
)

fun jeText(jmeno: String) = pripona(jmeno) in TEXTY

fun polozek(n: Int) = when (n) { 1 -> "1 položka"; in 2..4 -> "$n položky"; else -> "$n položek" }

fun verzeAplikace(ctx: Context): String = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""

fun jeMedium(jmeno: String) = druhJmena(jmeno).let { it == Druh.OBRAZEK || it == Druh.VIDEO }

fun zprava(ctx: Context, text: String) {
    Handler(Looper.getMainLooper()).post { Toast.makeText(ctx.applicationContext, text, Toast.LENGTH_LONG).show() }
}

fun uriPro(ctx: Context, f: File): Uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".soubory", f)

fun otevrit(ctx: Context, f: File, vyber: Boolean = false) {
    val i = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uriPro(ctx, f), mimeJmena(f.name))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // Dočasné kopie (trezor, NAS) jen ke čtení: úpravy by se stejně neuložily zpět.
    if (!f.absolutePath.startsWith(ctx.cacheDir.absolutePath)) i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    try {
        val cil = if (vyber) Intent.createChooser(i, "Otevřít v…") else i
        ctx.startActivity(cil.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: ActivityNotFoundException) {
        Trezor.nezamykat = false
        zprava(ctx, "Žádná aplikace tento soubor neumí otevřít")
    }
}

fun sdilet(ctx: Context, soubory: List<File>) {
    val uris = ArrayList(soubory.filter { it.isFile }.map { uriPro(ctx, it) })
    if (uris.isEmpty()) { zprava(ctx, "Složky sdílet nejde, jen soubory"); return }
    val i = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0]).setType(mimeJmena(soubory.first { it.isFile }.name))
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris).setType("*/*")
    }
    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(i, "Sdílet").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
