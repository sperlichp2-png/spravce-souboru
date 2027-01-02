package cz.sperlich.soubory

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.drawable.BitmapDrawable
import android.media.ExifInterface
import android.media.ThumbnailUtils
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.request.Options
import coil.size.Dimension
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okio.Path.Companion.toOkioPath
import java.io.File
import java.security.MessageDigest

/** Malý náhled fotky nebo videa do seznamu. [razitko] se mění se souborem, ať se po úpravě neukazuje starý. */
data class Nahled(val f: File, val razitko: Long)

/**
 * Hotové náhledy na disku (v soukromé složce aplikace). Bez nich se při každém posunutí seznamu znovu četla celá
 * fotka z fotoaparátu nebo hledal snímek z videa.
 * nahledy/<otisk složky>/.cesta + <otisk jména>-<změněno>-<velikost>
 */
object Nahledy {
    private const val STRANA = 512
    private const val MAX = 250_000_000L
    @Volatile private var koren: File? = null
    private val vyroba = Semaphore(4)
    /** Klíč posledního náhledu v paměti, aby ho prohlížeč ukázal hned, než se načte celá fotka. */
    private val klice = LruCache<String, String>(3000)

    fun init(ctx: Context) { koren = File(ctx.cacheDir, "nahledy") }

    fun pozadavek(ctx: Context, f: File, razitko: Long): ImageRequest {
        val k = "nahled:${f.path}:$razitko"
        klice.put(f.path, k)
        return ImageRequest.Builder(ctx).data(Nahled(f, razitko)).memoryCacheKey(k).crossfade(false).build()
    }

    /** Celá fotka, do načtení zastoupená náhledem. */
    fun velka(ctx: Context, f: File): ImageRequest =
        ImageRequest.Builder(ctx).data(f).apply { klice.get(f.path)?.let { placeholderMemoryCacheKey(MemoryCache.Key(it)) } }.crossfade(false).build()

    private fun otisk(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(12).joinToString("") { "%02x".format(it) }
    private fun slozkaPro(dir: String) = koren?.let { File(it, otisk(dir)) }

    /** null = náhled udělat nejde (poškozený soubor, neznámý formát). [sirka] = kolik bodů je potřeba. */
    suspend fun vezmi(ctx: Context, f: File, sirka: Int): Bitmap? {
        // Dočasně rozšifrované soubory, koš a skryté složky žádnou stopu nenechávají.
        val ukladat = !f.path.startsWith(ctx.cacheDir.path) && !f.path.contains("/.")
        val ulozeny = if (!ukladat) null else slozkaPro(f.parent ?: "/")?.let { File(it, "${otisk(f.name)}-${f.lastModified()}-${f.length()}") }
        ulozeny?.let { precti(it, sirka) }?.let { return it }
        // Víc najednou by jen ucpalo procesor; co mezitím odjelo z obrazovky, se tu ani nezačne.
        val b = vyroba.withPermit { vyrob(ctx, f) } ?: return null
        if (ulozeny != null) runCatching { uloz(ulozeny, b, f) }
        return b
    }

    private fun precti(s: File, sirka: Int): Bitmap? {
        if (!s.exists()) return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(s.path, o)
        if (o.outWidth <= 0) { s.delete(); return null }
        var vzorek = 1
        while (minOf(o.outWidth, o.outHeight) / (vzorek * 2) >= sirka) vzorek *= 2
        return BitmapFactory.decodeFile(s.path, BitmapFactory.Options().apply { inSampleSize = vzorek })
    }

    private fun vyrob(ctx: Context, f: File): Bitmap? {
        val video = druhJmena(f.name) == Druh.VIDEO
        // Systém mívá náhled hotový pro Galerii.
        val b = runCatching {
            val uri = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            ctx.contentResolver.query(uri, arrayOf("_id"), "_data = ?", arrayOf(f.path), null)?.use { c -> if (c.moveToFirst()) c.getLong(0) else null }
                ?.let { ctx.contentResolver.loadThumbnail(ContentUris.withAppendedId(uri, it), Size(STRANA, STRANA), null) }
        }.getOrNull()
        if (b != null && maxOf(b.width, b.height) >= 300) return b
        return runCatching {
            if (video) ThumbnailUtils.createVideoThumbnail(f, Size(STRANA, STRANA), null)
            else if (pripona(f.name) in setOf("jpg", "jpeg", "png", "webp", "bmp")) zmensena(f)
            else ImageDecoder.decodeBitmap(ImageDecoder.createSource(f)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val m = STRANA.toFloat() / maxOf(info.size.width, info.size.height)
                if (m < 1f) d.setTargetSize((info.size.width * m).toInt().coerceAtLeast(1), (info.size.height * m).toInt().coerceAtLeast(1))
            }
        }.getOrNull() ?: b
    }

    fun zeSouboru(f: File): Bitmap? = runCatching { zmensena(f) }.getOrNull()

    /** Zmenšení už při čtení: z velké fotky se nikdy nerozbaluje plné rozlišení. */
    private fun zmensena(f: File): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        val strana = maxOf(o.outWidth, o.outHeight)
        if (strana <= 0) return null
        o.inJustDecodeBounds = false
        o.inSampleSize = 1
        while (strana / (o.inSampleSize * 2) >= STRANA) o.inSampleSize *= 2
        val b = BitmapFactory.decodeFile(f.path, o) ?: return null
        val stupne = if (o.outMimeType != "image/jpeg") 0 else runCatching {
            when (ExifInterface(f.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) { 3, 4 -> 180; 5, 6 -> 90; 7, 8 -> 270; else -> 0 }
        }.getOrDefault(0)
        val m = minOf(1f, STRANA.toFloat() / maxOf(b.width, b.height))
        if (stupne == 0 && m == 1f) return b
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postScale(m, m); postRotate(stupne.toFloat()) }, true)
    }

    private fun uloz(cil: File, b: Bitmap, f: File) {
        val dir = cil.parentFile!!
        if (dir.mkdirs() || !File(dir, ".cesta").exists()) File(dir, ".cesta").writeText(f.parent ?: "/")
        val tmp = File(dir, cil.name + "." + System.nanoTime())
        try {
            tmp.outputStream().use { b.compress(if (b.hasAlpha()) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.JPEG, 82, it) }
            // Mezitím mohl soubor zmizet do trezoru.
            if (f.exists()) tmp.renameTo(cil)
        } finally {
            tmp.delete()
        }
    }

    /** Soubor nebo složka zmizely (trezor, zámek, koš, přejmenování): jejich náhledy musí pryč taky. */
    fun zapomen(f: File) {
        val k = koren ?: return
        val o = otisk(f.name)
        slozkaPro(f.parent ?: "/")?.listFiles()?.forEach { if (it.name.startsWith("$o-")) it.delete() }
        if (!jeMedium(f.name)) k.listFiles()?.forEach { d ->
            val c = runCatching { File(d, ".cesta").readText() }.getOrNull()
            if (c == null || c == f.path || c.startsWith(f.path + "/")) d.deleteRecursively()
        }
    }

    /** Po spuštění: pryč s náhledy souborů, které už neexistují nebo jsou v zamčené složce, a hlídat velikost. */
    fun uklid() {
        val k = koren ?: return
        k.listFiles()?.forEach { d ->
            val c = runCatching { File(File(d, ".cesta").readText()) }.getOrNull()
            val zamceno = c != null && generateSequence(c) { it.parentFile }.any { File(it, Zamek.SLOZKA).isDirectory }
            val jmena = if (zamceno) null else c?.list()
            if (jmena == null) { d.deleteRecursively(); return@forEach }
            val zije = jmena.mapTo(HashSet()) { otisk(it) }
            d.listFiles()?.forEach { if (it.name != ".cesta" && it.name.substringBefore('-') !in zije) it.delete() }
        }
        val vse = k.walkTopDown().filter { it.isFile && it.name != ".cesta" }.map { Triple(it, it.lastModified(), it.length()) }.sortedBy { it.second }.toList()
        var celkem = vse.sumOf { it.third }
        for (x in vse) { if (celkem <= MAX) break; x.first.delete(); celkem -= x.third }
    }
}

class NahledFetcher(private val data: Nahled, private val options: Options) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val sirka = (options.size.width as? Dimension.Pixels)?.px ?: 360
        val b = Nahledy.vezmi(options.context, data.f, sirka)
            ?: return SourceResult(ImageSource(data.f.toOkioPath()), mimeJmena(data.f.name), DataSource.DISK)
        return DrawableResult(BitmapDrawable(options.context.resources, b), isSampled = true, dataSource = DataSource.DISK)
    }

    class Factory : Fetcher.Factory<Nahled> {
        override fun create(data: Nahled, options: Options, imageLoader: ImageLoader): Fetcher = NahledFetcher(data, options)
    }
}

/** Naposledy načtené seznamy. Obrazovka je ukáže hned a na pozadí si je obnoví. */
class PametSeznamu<T>(private val nejvic: Int) {
    private val m = object : LinkedHashMap<String, T>(16, .75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, T>?) = size > nejvic
    }
    @Synchronized operator fun get(k: String): T? = m[k]
    @Synchronized operator fun set(k: String, v: T) { m[k] = v }
    @Synchronized fun zapomen(k: String) { m.remove(k) }
}
