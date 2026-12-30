package cz.sperlich.soubory

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Duration
import java.time.LocalDateTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class Plan(val popis: String, val dni: Long) { RUCNE("Jen ručně", 0), DENNE("Každý den", 1), TYDNE("Každý týden", 7) }

/** [nas] = id připojení, null = složka v telefonu (SD karta). [overeno] = do cíle už se jednou zálohovalo. */
data class Uloha(
    val id: String, val nazev: String, val zdroj: String, val nas: String?, val cil: String,
    val plan: Plan, val hodina: Int, val jenWifi: Boolean, val jenNabijeni: Boolean, val vytvoreno: Long
)

data class StavZalohy(val kdy: Long, val ok: Boolean, val text: String, val posledniOk: Long)
data class BehZalohy(val text: String, val podil: Float)

object Zalohy {
    var ulohy by mutableStateOf<List<Uloha>>(emptyList())
        private set
    val stavy = mutableStateMapOf<String, StavZalohy>()
    /** Právě běžící zálohy. */
    val behy = mutableStateMapOf<String, BehZalohy>()
    internal val zastavene: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val pracuje: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("zalohy", Context.MODE_PRIVATE)
    private fun wm(ctx: Context) = WorkManager.getInstance(ctx.applicationContext)

    fun init(ctx: Context) {
        val a = runCatching { JSONArray(prefs(ctx).getString("ulohy", "[]")) }.getOrDefault(JSONArray())
        ulohy = (0 until a.length()).mapNotNull { i ->
            runCatching {
                val o = a.getJSONObject(i)
                Uloha(
                    o.getString("id"), o.getString("nazev"), o.getString("zdroj"), o.optString("nas").ifEmpty { null }, o.getString("cil"),
                    Plan.valueOf(o.getString("plan")), o.getInt("hodina"), o.getBoolean("wifi"), o.getBoolean("nabijeni"), o.optLong("vytvoreno")
                )
            }.getOrNull()
        }
        ulohy.forEach { u ->
            prefs(ctx).getString("stav-${u.id}", null)?.let { s ->
                runCatching { JSONObject(s).let { StavZalohy(it.getLong("kdy"), it.getBoolean("ok"), it.getString("text"), it.getLong("posledniOk")) } }.getOrNull()?.let { stavy[u.id] = it }
            }
            // Kdyby systém plán ztratil, tady se obnoví; existujícímu se nic nestane.
            if (u.plan != Plan.RUCNE) runCatching { naplanuj(ctx, u, ExistingPeriodicWorkPolicy.KEEP) }
        }
    }

    fun najdi(id: String) = ulohy.firstOrNull { it.id == id }

    private fun zapis(ctx: Context, l: List<Uloha>) {
        ulohy = l
        val a = JSONArray()
        l.forEach {
            a.put(
                JSONObject().put("id", it.id).put("nazev", it.nazev).put("zdroj", it.zdroj).put("nas", it.nas ?: "").put("cil", it.cil).put("plan", it.plan.name)
                    .put("hodina", it.hodina).put("wifi", it.jenWifi).put("nabijeni", it.jenNabijeni).put("vytvoreno", it.vytvoreno)
            )
        }
        prefs(ctx).edit().putString("ulohy", a.toString()).apply()
    }

    fun uloz(ctx: Context, u: Uloha) {
        zapis(ctx, if (najdi(u.id) != null) ulohy.map { if (it.id == u.id) u else it } else ulohy + u)
        // Po uložení se smí začít i v prázdné složce (nový disk, jiný cíl).
        prefs(ctx).edit().putBoolean("overeno-${u.id}", false).apply()
        if (u.plan == Plan.RUCNE) wm(ctx).cancelUniqueWork("zaloha-${u.id}") else naplanuj(ctx, u, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE)
    }

    /** Smaže jen úlohu, zálohované soubory zůstanou. */
    fun smaz(ctx: Context, id: String) {
        zastav(ctx, id)
        wm(ctx).cancelUniqueWork("zaloha-$id")
        zapis(ctx, ulohy.filter { it.id != id })
        stavy.remove(id)
        prefs(ctx).edit().remove("stav-$id").remove("overeno-$id").apply()
    }

    fun overeno(ctx: Context, id: String) = prefs(ctx).getBoolean("overeno-$id", false)
    internal fun nastavOvereno(ctx: Context, id: String) { prefs(ctx).edit().putBoolean("overeno-$id", true).apply() }

    internal fun stav(ctx: Context, id: String, ok: Boolean, text: String) {
        val ted = System.currentTimeMillis()
        val s = StavZalohy(ted, ok, text, if (ok) ted else stavy[id]?.posledniOk ?: 0)
        if (najdi(id) == null) return
        stavy[id] = s
        prefs(ctx).edit().putString("stav-$id", JSONObject().put("kdy", s.kdy).put("ok", ok).put("text", text).put("posledniOk", s.posledniOk).toString()).apply()
    }

    /** Za jak dlouho bude nejbližší zvolená hodina. */
    fun prodleva(ted: LocalDateTime, hodina: Int): Duration {
        val dnes = ted.toLocalDate().atTime(hodina, 0)
        return Duration.between(ted, if (dnes.isAfter(ted)) dnes else dnes.plusDays(1))
    }

    private fun naplanuj(ctx: Context, u: Uloha, jak: ExistingPeriodicWorkPolicy) {
        val podminky = Constraints.Builder().setRequiresCharging(u.jenNabijeni).setRequiresBatteryNotLow(!u.jenNabijeni)
            .setRequiredNetworkType(if (u.nas != null) NetworkType.CONNECTED else NetworkType.NOT_REQUIRED).build()
        wm(ctx).enqueueUniquePeriodicWork(
            "zaloha-${u.id}", jak,
            PeriodicWorkRequestBuilder<ZalohaWorker>(u.plan.dni, TimeUnit.DAYS).setInputData(workDataOf("id" to u.id)).setConstraints(podminky)
                .setInitialDelay(prodleva(LocalDateTime.now(), u.hodina).toMillis(), TimeUnit.MILLISECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES).build()
        )
    }

    fun spust(ctx: Context, id: String, obnovit: Boolean = false) {
        zastavene.remove(id)
        behy[id] = BehZalohy("Spouštím…", -1f)
        wm(ctx).enqueueUniqueWork(
            "zaloha-ted-$id", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<ZalohaWorker>().setInputData(workDataOf("id" to id, "rucne" to true, "obnovit" to obnovit)).build()
        )
    }

    fun zastav(ctx: Context, id: String) {
        zastavene += id
        wm(ctx).cancelUniqueWork("zaloha-ted-$id")
        if (id !in pracuje) behy.remove(id)
    }

    internal fun zacni(id: String) = pracuje.add(id)
    internal fun skonci(id: String) { pracuje.remove(id); behy.remove(id) }

    fun naWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val n = runCatching { cm.getNetworkCapabilities(cm.activeNetwork) }.getOrNull() ?: return false
        return n.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || n.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    /** null = v pořádku, jinak proč takhle zálohovat nejde. */
    fun kontrolaCest(zdroj: String, nas: String?, cil: String): String? {
        if (zdroj.isBlank()) return "Vyber, co zálohovat"
        if (cil.isBlank()) return "Vyber, kam zálohovat"
        if (nas != null) return if (cil.trimEnd('/').isEmpty()) "Vyber na NAS konkrétní složku" else null
        val z = zdroj.trimEnd('/') + "/"
        val c = cil.trimEnd('/') + "/"
        return if (c.startsWith(z) || z.startsWith(c)) "Záloha nemůže být uvnitř zálohované složky ani naopak" else null
    }
}

class ZalohaWorker(ctx: Context, parametry: WorkerParameters) : CoroutineWorker(ctx, parametry) {
    private val ctx get() = applicationContext

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val id = inputData.getString("id") ?: return@withContext Result.failure()
        val u = Zalohy.najdi(id) ?: return@withContext Result.failure()
        val rucne = inputData.getBoolean("rucne", false)
        val obnovit = inputData.getBoolean("obnovit", false)
        // Ruční a plánovaná záloha se nesmí potkat.
        if (!Zalohy.zacni(id)) return@withContext if (rucne) Result.failure() else Result.retry()
        val zacatek = SystemClock.elapsedRealtime()
        if (!rucne) Zalohy.zastavene.remove(id)
        fun bezi() = !isStopped && id !in Zalohy.zastavene && SystemClock.elapsedRealtime() - zacatek < 5 * 3_600_000L
        var cil: CilZalohy? = null
        try {
            // Bez výjimky z úspory baterie tohle na pozadí systém nepovolí; pak má záloha asi 10 minut a příště naváže.
            runCatching { setForeground(ForegroundInfo(u.id.hashCode(), oznameni(u, "Připravuji…", -1f), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)) }
            if (u.nas != null && u.jenWifi && !Zalohy.naWifi(ctx)) throw ChybaProCloveka("Telefon nebyl na Wi-Fi")
            val c = if (u.nas == null) LokalniCil(File(u.cil)) else {
                val p = PripojeniUloziste.najdi(u.nas) ?: throw ChybaProCloveka("Připojení k NAS bylo smazané, uprav zálohu")
                NasCil(ctx, p, u.cil) { bezi() }
            }
            cil = c
            if (obnovit && u.zdroj == Trezor.slozka.path && Trezor.existuje()) throw ChybaProCloveka("Trezor v telefonu už je. Obnovení by smíchalo dva různé, proto se nespustilo.")
            var naposledy = 0L
            val prace = Zalohovani(File(u.zdroj), c, { if (!bezi()) throw Zruseno() }) { text, hotovo, celkem ->
                val ted = SystemClock.elapsedRealtime()
                if (ted - naposledy > 700 || celkem == 0L) {
                    naposledy = ted
                    val podil = if (celkem > 0) (hotovo.toFloat() / celkem).coerceIn(0f, 1f) else -1f
                    Zalohy.behy[id] = BehZalohy(text, podil)
                    ukaz(u.id.hashCode(), oznameni(u, text, podil))
                }
            }
            val v = if (obnovit) prace.obnov() else prace.zalohuj(id, Zalohy.overeno(ctx, id))
            if (obnovit) { Soubory.ohlasit(ctx, v.nove); AppScope.launch { Zmeny.nahlas() } } else Zalohy.nastavOvereno(ctx, id)
            val co = if (obnovit) "Obnoveno" else "Nahráno"
            val text = (if (v.souboru == 0) (if (obnovit) "Nic nechybělo" else "Všechno už bylo zálohované") else "$co: ${polozek(v.souboru)} (${velikost(v.bajtu)})") +
                if (v.chyby.isEmpty()) "" else ". Nepovedlo se: ${v.chyby.size}, třeba ${v.chyby.first()}"
            Zalohy.stav(ctx, id, v.chyby.isEmpty(), text)
            if (v.chyby.isNotEmpty()) upozorni(u)
            Result.success()
        } catch (e: Exception) {
            val zruseno = generateSequence<Throwable>(e) { it.cause }.take(10).any { it is Zruseno } || isStopped
            when {
                id in Zalohy.zastavene -> { Zalohy.stav(ctx, id, false, "Zastaveno. Příště naváže tam, kde skončila."); Result.failure() }
                zruseno -> { Zalohy.stav(ctx, id, false, "Systém zálohu přerušil, naváže později."); Result.retry() }
                else -> {
                    Zalohy.stav(ctx, id, false, chybaText(e))
                    upozorni(u)
                    if (!rucne && runAttemptCount < 6) Result.retry() else Result.failure()
                }
            }
        } finally {
            cil?.close()
            Zalohy.skonci(id)
        }
    }

    private fun nm() = ctx.getSystemService(NotificationManager::class.java)

    private fun otevrit() = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun oznameni(u: Uloha, text: String, podil: Float): Notification {
        nm().createNotificationChannel(NotificationChannel("zaloha", "Průběh záloh", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(ctx, "zaloha").setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle("Záloha: ${u.nazev}").setContentText(text)
            .setProgress(100, (podil * 100).toInt().coerceAtLeast(0), podil < 0).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(otevrit())
            .setVisibility(Notification.VISIBILITY_PRIVATE).build()
    }

    /** Plánovaná záloha, která se několik dní nepovedla, se musí ozvat. Jednotlivé výpadky neobtěžují. */
    private fun upozorni(u: Uloha) {
        if (u.plan == Plan.RUCNE) return
        val naposledy = Zalohy.stavy[u.id]?.posledniOk?.takeIf { it > 0 } ?: u.vytvoreno
        val dni = (System.currentTimeMillis() - naposledy) / 86_400_000L
        if (dni < u.plan.dni + 2) return
        nm().createNotificationChannel(NotificationChannel("zaloha-chyba", "Nepovedené zálohy", NotificationManager.IMPORTANCE_DEFAULT))
        ukaz(
            u.id.hashCode() + 1,
            Notification.Builder(ctx, "zaloha-chyba").setSmallIcon(android.R.drawable.stat_notify_error).setContentTitle("Záloha „${u.nazev}“ se $dni dní nepovedla")
                .setContentText(Zalohy.stavy[u.id]?.text).setContentIntent(otevrit()).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE).build()
        )
    }

    @SuppressLint("MissingPermission")
    private fun ukaz(cislo: Int, n: Notification) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        nm().notify(cislo, n)
    }
}
