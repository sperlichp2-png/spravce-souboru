package cz.sperlich.soubory

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class Prenos(val nazev: String) {
    var text by mutableStateOf(nazev)
    var podil by mutableFloatStateOf(-1f)
    var ceka by mutableStateOf(true)
    @Volatile var zruseno = false
}

/**
 * Kopírování a přesouvání, při kterém jde aplikaci dál používat i zhasnout telefon.
 * Přenosy jdou po jednom: disk ani NAS se nezahltí a pořadí je předvídatelné.
 */
object Prenosy {
    val seznam = mutableStateListOf<Prenos>()
    private val fronta = Mutex()
    /** Je aplikace vidět? Jinak se výsledek hlásí oznámením. */
    @Volatile var viditelna = false
    private var naposledy = 0L

    /** Volá se z hlavního vlákna. null = nepovedlo se nebo zrušeno, uživatel už to ví. */
    suspend fun <T> proved(ctx: Context, nazev: String, blok: suspend () -> T): T? {
        val a = ctx.applicationContext
        val t = Prenos(nazev)
        seznam += t
        spustSluzbu(a)
        return try {
            fronta.withLock {
                if (t.zruseno) throw Zruseno()
                t.ceka = false
                withContext(Dispatchers.IO + Prubeh.vlakno.asContextElement(t)) { blok() }
            }
        } catch (e: Zruseno) {
            oznam(a, "Zrušeno: $nazev")
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            oznam(a, "$nazev se nedokončilo. ${chybaText(e)}")
            null
        } finally {
            seznam -= t
            if (seznam.isEmpty()) { Nas.odpojitPrenosy(); PrenosService.konec() }
        }
    }

    fun zrusVse() = seznam.toList().forEach { it.zruseno = true }

    fun oznam(ctx: Context, text: String, tlacitko: String? = null, akce: () -> Unit = {}) {
        if (viditelna) Oznameni.ukaz(text, tlacitko, akce)
        else {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel("prenos-hotovo", "Dokončené přenosy", NotificationManager.IMPORTANCE_DEFAULT))
            posli(
                ctx, 7002, Notification.Builder(ctx, "prenos-hotovo").setSmallIcon(android.R.drawable.stat_sys_download_done).setContentTitle(text)
                    .setContentIntent(otevrit(ctx)).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE).build()
            )
        }
    }

    internal fun pokrok(ctx: Context) {
        val ted = SystemClock.elapsedRealtime()
        if (ted - naposledy < 700) return
        naposledy = ted
        posli(ctx, 7001, prubeh(ctx))
    }

    internal fun prubeh(ctx: Context): Notification {
        ctx.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("prenos", "Průběh přenosů", NotificationManager.IMPORTANCE_LOW))
        val l = seznam.toList()
        val t = l.firstOrNull { !it.ceka } ?: l.firstOrNull()
        val zrusit = PendingIntent.getService(ctx, 1, Intent(ctx, PrenosService::class.java).setAction("zrusit"), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(ctx, "prenos").setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle(t?.text ?: "Přenos souborů")
            .setContentText(if (l.size > 1) "Další ve frontě: ${l.size - 1}" else null)
            .setProgress(100, ((t?.podil ?: -1f) * 100).toInt().coerceAtLeast(0), (t?.podil ?: -1f) < 0).setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(otevrit(ctx)).setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(Notification.Action.Builder(null, "Zrušit", zrusit).build()).build()
    }

    private fun otevrit(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    @SuppressLint("MissingPermission")
    private fun posli(ctx: Context, cislo: Int, n: Notification) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        ctx.getSystemService(NotificationManager::class.java).notify(cislo, n)
    }

    // Bez služby by přenos běžel taky, jen by ho systém po odchodu z aplikace mohl ukončit.
    private fun spustSluzbu(ctx: Context) {
        AppScope.launch {
            // Chvilkové věci (přejmenování na stejném disku) oznámení nepotřebují.
            delay(700)
            if (seznam.isNotEmpty()) runCatching { ctx.startForegroundService(Intent(ctx, PrenosService::class.java)) }
        }
    }
}

/** Drží aplikaci naživu, dokud běží přenos. Práci dělá [Prenosy]. */
class PrenosService : Service() {
    /**
     * Službu smí zastavit jen ona sama, a to až po startForeground. Zastavení zvenku dřív, než naběhne, by Android potrestal pádem aplikace.
     * stopSelf s číslem navíc nezruší start, který mezitím přišel s dalším přenosem.
     */
    companion object {
        private var bezici: PrenosService? = null
        fun konec() { bezici?.let { it.stopSelf(it.posledni) } }
    }

    private var posledni = 0
    private var zamek: PowerManager.WakeLock? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        if (i?.action == "zrusit") Prenosy.zrusVse()
        posledni = startId
        runCatching { startForeground(7001, Prenosy.prubeh(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }
        bezici = this
        if (Prenosy.seznam.isEmpty()) stopSelf(startId)
        else if (zamek == null) zamek = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "spravce:prenos").apply { acquire(6 * 3_600_000L) }
        return START_NOT_STICKY
    }

    /** Android 15 dává přenosům na pozadí nejvýš 6 hodin denně. */
    override fun onTimeout(startId: Int, fgsType: Int) { Prenosy.zrusVse(); stopSelf() }

    override fun onDestroy() { if (bezici === this) bezici = null; zamek?.let { if (it.isHeld) it.release() }; zamek = null; super.onDestroy() }
}

/** Rozpracované kopie mají skryté jméno. Když telefon uprostřed vypadne, po dalším spuštění se uklidí. */
object Rozpracovane {
    private const val PREDPONA = ".rozpracovane-"
    private fun p(ctx: Context) = ctx.getSharedPreferences("rozpracovane", Context.MODE_PRIVATE)

    @Synchronized private fun zmen(ctx: Context, f: (Set<String>) -> Set<String>) { p(ctx).edit().putStringSet("l", f(p(ctx).getStringSet("l", emptySet()).orEmpty())).commit() }

    fun nove(ctx: Context, dir: File): File = File(dir, PREDPONA + UUID.randomUUID()).also { f -> zmen(ctx) { it + f.path } }

    /** Hotovou kopii dá na místo; obsazené jméno nepřepíše. */
    fun hotovo(ctx: Context, tmp: File, cil: File): File {
        val c = if (cil.exists()) Soubory.volneJmeno(cil.parentFile!!, cil.name) else cil
        if (!tmp.renameTo(c)) throw java.io.IOException("${cil.name} nejde uložit")
        zmen(ctx) { it - tmp.path }
        return c
    }

    fun zahod(ctx: Context, tmp: File) { tmp.deleteRecursively(); zmen(ctx) { it - tmp.path } }

    fun uklid(ctx: Context, stare: Set<String> = p(ctx).getStringSet("l", emptySet()).orEmpty().toSet()) {
        stare.map { File(it) }.filter { it.name.startsWith(PREDPONA) }.forEach { zahod(ctx, it) }
    }
}
