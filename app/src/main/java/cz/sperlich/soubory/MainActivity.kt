package cz.sperlich.soubory

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cz.sperlich.soubory.ui.AplikaceObr
import cz.sperlich.soubory.ui.ArchivObr
import cz.sperlich.soubory.ui.BocniMenu
import cz.sperlich.soubory.ui.DomuObr
import cz.sperlich.soubory.ui.DvaPanelyObr
import cz.sperlich.soubory.ui.EditorObr
import cz.sperlich.soubory.ui.FiltrHledani
import cz.sperlich.soubory.ui.HledaniObr
import cz.sperlich.soubory.ui.KosObr
import cz.sperlich.soubory.ui.MoznostiObr
import cz.sperlich.soubory.ui.RozborObr
import cz.sperlich.soubory.ui.Tema
import cz.sperlich.soubory.ui.jeTmavy
import cz.sperlich.soubory.ui.MediaDruh
import cz.sperlich.soubory.ui.MediaObr
import cz.sperlich.soubory.ui.NasObr
import cz.sperlich.soubory.ui.NasSeznamObr
import cz.sperlich.soubory.ui.ProhlizecObr
import cz.sperlich.soubory.ui.PrubehDialog
import cz.sperlich.soubory.ui.SeznamDruh
import cz.sperlich.soubory.ui.SeznamObr
import cz.sperlich.soubory.ui.SlozkaObr
import cz.sperlich.soubory.ui.TrezorFotoObr
import cz.sperlich.soubory.ui.TrezorObr
import cz.sperlich.soubory.ui.CekaNaVlozeni
import cz.sperlich.soubory.ui.HledaniNasObr
import cz.sperlich.soubory.ui.KosNasObr
import cz.sperlich.soubory.ui.NasFotkyObr
import cz.sperlich.soubory.ui.PrenosyPruh
import cz.sperlich.soubory.ui.UlozitObr
import cz.sperlich.soubory.ui.ZalohaUpravaObr
import cz.sperlich.soubory.ui.ZalohyObr
import cz.sperlich.soubory.ui.ZamekObr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Obrazovky aplikace. Stav, který má přežít návrat zpět, si drží přímo instance. */
sealed class Obr {
    data object Domu : Obr()

    class Slozka(val koren: File, val nazev: String, start: File = koren) : Obr() {
        var dir by mutableStateOf(start)
        var posledniDir: File? = null
        /** Zpět vede tam, odkud se sem přišlo. Složka otevřená z oblíbených se jím zavře, místo aby lezla k nadřazeným. */
        val historie = Historie<File>()
        /** Kde byl seznam posunutý, když se z něj odešlo hlouběji. */
        val posledni = HashMap<String, Int>()
        val stavMrizky = LazyGridState()
        val vybrane = mutableStateListOf<File>()
        val stav = LazyListState()
    }

    /** [slozka] = jen fotky z jedné složky (album). */
    class Media(val titulek: String, val druh: MediaDruh, val slozka: File? = null) : Obr() {
        val stavAlb = LazyGridState()
        val vybrane = mutableStateListOf<File>()
        val stav = LazyGridState()
    }

    class Seznam(val titulek: String, val druh: SeznamDruh) : Obr() {
        val vybrane = mutableStateListOf<File>()
        val stav = LazyListState()
    }

    /** Každý panel je [Slozka] nebo [Nas]. */
    class DvaPanely(levy: Obr, pravy: Obr) : Obr() {
        var levy by mutableStateOf(levy)
        var pravy by mutableStateOf(pravy)
        var aktivni by mutableIntStateOf(0)
    }

    class HledaniNas(val p: Pripojeni, val koren: String, val nazev: String) : Obr() {
        var text by mutableStateOf("")
        var filtr by mutableStateOf(FiltrHledani.VSE)
        var velke by mutableStateOf(false)
        var nove by mutableStateOf(false)
        /** Vše nalezené při jediném průchodu; další hledání už jen filtruje. Jen z hlavního vlákna. */
        val vse = ArrayList<Pair<String, VzdSoubor>>()
        var pocet by mutableIntStateOf(0)
        var cele by mutableStateOf(false)
        val vybrane = mutableStateListOf<VzdSoubor>()
        val stav = LazyListState()
    }

    class NasFotky(val p: Pripojeni, val soubory: List<VzdSoubor>, val start: Int) : Obr()

    class Hledani(val koren: File, val nazev: String) : Obr() {
        var text by mutableStateOf("")
        var filtr by mutableStateOf(FiltrHledani.VSE)
        var velke by mutableStateOf(false)
        var nove by mutableStateOf(false)
        var nalezy: List<File>? = null
        val vybrane = mutableStateListOf<File>()
        val stav = LazyListState()
    }

    class Rozbor(val koren: File) : Obr() {
        var zalozka by mutableIntStateOf(0)
        var dir by mutableStateOf(koren)
        val vybrane = mutableStateListOf<File>()
    }

    class Archiv(val f: File) : Obr()
    class Editor(val f: File) : Obr() { var rozepsano: String? = null }
    data object Moznosti : Obr()
    data object Aplikace : Obr()
    data object Kos : Obr()
    data object Trezor : Obr()
    data object NasSeznam : Obr()
    data object Zalohy : Obr()
    /** Kam uložit soubory poslané z jiné aplikace. */
    data object Ulozit : Obr()

    /** Rozepsaná záloha; [puvodni] = úprava existující. */
    class ZalohaUprava(val puvodni: Uloha?) : Obr() {
        var zdroj by mutableStateOf(puvodni?.zdroj ?: "")
        var nas by mutableStateOf(if (puvodni != null) puvodni.nas else PripojeniUloziste.seznam.firstOrNull()?.id)
        var cil by mutableStateOf(puvodni?.cil ?: "")
        /** Cíl vybral uživatel, návrh ho nesmí přepsat. */
        var rucniCil = puvodni != null
        var plan by mutableStateOf(puvodni?.plan ?: Plan.DENNE)
        var hodina by mutableIntStateOf(puvodni?.hodina ?: 2)
        var jenWifi by mutableStateOf(puvodni?.jenWifi ?: true)
        var jenNabijeni by mutableStateOf(puvodni?.jenNabijeni ?: true)
    }

    class Nas(val p: Pripojeni) : Obr() {
        var dir by mutableStateOf<String?>(null)
        var domov: String? = null
        val historie = Historie<String>()
        val posledni = HashMap<String, Int>()
        var posledniDir: String? = null
        val vybrane = mutableStateListOf<VzdSoubor>()
        val stav = LazyListState()
    }

    /** Koš na NAS. */
    class KosNas(val p: Pripojeni) : Obr()

    class Zamek(val misto: Misto) : Obr() {
        var dir by mutableStateOf("")
        val vybrane = mutableStateListOf<String>()
        val stav = LazyListState()
    }

    class Prohlizec(val soubory: List<File>, val start: Int) : Obr()
    class TrezorFoto(val polozky: List<VTrezoru>, val start: Int) : Obr()
}

/** Cesta zpátky. Návrat do složky, kterou už se prošlo, ji zkrátí místo prodloužení. */
class Historie<T> {
    private val l = androidx.compose.runtime.mutableStateListOf<T>()
    val prazdna get() = l.isEmpty()
    fun odchod(odkud: T, kam: T) {
        val i = l.indexOf(kam)
        if (i >= 0) while (l.size > i) l.removeAt(l.lastIndex) else if (odkud != kam) l.add(odkud)
    }
    fun zpet(): T? = if (l.isEmpty()) null else l.removeAt(l.lastIndex)
}

object Nav {
    val zasobnik = mutableStateListOf<Obr>(Obr.Domu)
    fun jdi(o: Obr) { zasobnik.add(o) }
    fun zpet() { if (zasobnik.size > 1) zasobnik.removeAt(zasobnik.lastIndex) }
    fun domu() { while (zasobnik.size > 1) zasobnik.removeAt(zasobnik.lastIndex) }

    /** Výběr místa pro to, co čeká ve schránce. Složka, ze které se odchází, zůstane pod Zpět. */
    fun vyberMista() { zasobnik.removeAll { it is Obr.Ulozit }; jdi(Obr.Ulozit) }
}

class MainActivity : ComponentActivity() {
    private var pristup by mutableStateOf(false)
    private var zastaveno = 0L
    private val casovac = android.os.Handler(android.os.Looper.getMainLooper())
    private val zamkniPoCase = Runnable { Trezor.zamknout(); Zamky.zamknout() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Trezor.vycistitDocasne(this)
        if (savedInstanceState == null) prijmiSdilene(intent)
        setContent {
            Tema {
                val tmavy = jeTmavy()
                val okno = window
                LaunchedEffect(tmavy) {
                    androidx.core.view.WindowCompat.getInsetsController(okno, okno.decorView).apply {
                        isAppearanceLightStatusBars = !tmavy
                        isAppearanceLightNavigationBars = !tmavy
                    }
                }
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    if (pristup) Hlavni() else Povoleni()
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        prijmiSdilene(intent)
    }

    /** Soubory poslané přes Sdílet se připraví do schránky a uživatel vybere, kam je uložit. */
    private fun prijmiSdilene(i: Intent?) {
        val uris = when (i?.action) {
            Intent.ACTION_SEND -> listOfNotNull(androidx.core.content.IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> androidx.core.content.IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        // Jen cizí content://. Přes file:// nebo vlastní adresu by nám jiná aplikace mohla podstrčit naše soukromé soubory.
        }.filter { it.scheme == "content" && it.authority?.startsWith(packageName) != true }.take(500)
        if (uris.isEmpty()) { zprava(this, "Tady není žádný soubor k uložení"); return }
        AppScope.launch {
            val pol = withContext(Dispatchers.IO) {
                uris.map { u -> runCatching { Trezor.zdrojZUri(this@MainActivity, u).let { Polozka.Uri(u, it.jmeno, it.delka) } }.getOrElse { Polozka.Uri(u, "soubor", -1) } }
            }
            Schranka.nastav(pol, false)
            // Vždy od začátku: nejdřív výběr místa, ne složka, ve které aplikace zrovna zůstala.
            Nav.domu()
            cz.sperlich.soubory.ui.Menu.zavrit()
            Nav.jdi(Obr.Ulozit)
        }
    }

    override fun onDestroy() {
        if (isFinishing) Nas.odpojitVse()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        casovac.removeCallbacks(zamkniPoCase)
        Prenosy.viditelna = true
        pristup = Environment.isExternalStorageManager()
        Zmeny.nahlas()
        // Vracíme se z jiné aplikace, kde byl otevřený soubor z trezoru.
        if (zastaveno > 0) {
            if (SystemClock.elapsedRealtime() - zastaveno > 60_000) { Trezor.zamknout(); Zamky.zamknout() }
            zastaveno = 0
            Trezor.vycistitDocasne(this)
        }
    }

    override fun onStop() {
        super.onStop()
        Prenosy.viditelna = false
        if (isChangingConfigurations) return
        if (Trezor.nezamykat) {
            Trezor.nezamykat = false
            zastaveno = SystemClock.elapsedRealtime()
            // Klíč nezůstane v paměti, ani když se do aplikace už nikdo nevrátí.
            casovac.postDelayed(zamkniPoCase, 60_000)
        } else {
            Trezor.zamknout()
            Zamky.zamknout()
            Zamky.uklidit(this)
        }
    }
}

@Composable
internal fun Hlavni() {
    val o = Nav.zasobnik.last()
    // Odemčený obsah a kódy se nemají objevit na snímku obrazovky ani v přehledu aplikací.
    val tajne = Trezor.odemceno || Zamky.otevreny != null || o is Obr.Zamek || o is Obr.Trezor || o is Obr.NasSeznam || o is Obr.Nas || o is Obr.KosNas || o is Obr.HledaniNas || o is Obr.NasFotky ||
        (o is Obr.DvaPanely && (o.levy is Obr.Nas || o.pravy is Obr.Nas))
    val okno = (LocalContext.current as? android.app.Activity)?.window
    LaunchedEffect(tajne) {
        val f = android.view.WindowManager.LayoutParams.FLAG_SECURE
        if (tajne) okno?.addFlags(f) else okno?.clearFlags(f)
        // Cizí okno přes obrazovku by mohlo odchytit klepnutí nebo napodobit pole na kód.
        if (Build.VERSION.SDK_INT >= 31) runCatching { okno?.setHideOverlayWindows(tajne) }
    }
    BackHandler(Nav.zasobnik.size > 1) { Nav.zpet() }
    // Po uložení nebo zrušení už výběr místa nemá smysl, Zpět ho přeskočí.
    LaunchedEffect(Schranka.polozky.isEmpty()) { if (Schranka.polozky.isEmpty() && Nav.zasobnik.size > 1) Nav.zasobnik.removeAll { it is Obr.Ulozit } }
    // Složky mají vlastní lištu s tlačítkem Vložit, jinde se aspoň připomene, že něco čeká.
    val ceka = Schranka.polozky.isNotEmpty() && o !is Obr.Slozka && o !is Obr.Nas && o !is Obr.DvaPanely && o !is Obr.Prohlizec && o !is Obr.NasFotky && o !is Obr.TrezorFoto && o !is Obr.Editor
    val prenosy = Prenosy.seznam.isNotEmpty()
    OznameniPrenosu(prenosy)
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).then(if (ceka || prenosy) Modifier.consumeWindowInsets(WindowInsets.navigationBars) else Modifier)) {
            BocniMenu(o) {
                AnimatedContent(o, transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(90)) }, label = "obrazovka") { cil ->
                    ObsahObrazovky(cil)
                }
            }
        }
        if (ceka) Box(if (prenosy) Modifier.consumeWindowInsets(WindowInsets.navigationBars) else Modifier) { CekaNaVlozeni() }
        if (prenosy) PrenosyPruh()
    }
    PrubehDialog()
    val zpravy = remember { SnackbarHostState() }
    LaunchedEffect(Unit) {
        Oznameni.tok.collect { z ->
            zpravy.currentSnackbarData?.dismiss()
            launch {
                val r = zpravy.showSnackbar(z.text, z.tlacitko, duration = if (z.tlacitko != null) SnackbarDuration.Long else SnackbarDuration.Short)
                if (r == SnackbarResult.ActionPerformed) z.akce()
            }
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        SnackbarHost(zpravy, Modifier.navigationBarsPadding().padding(bottom = 84.dp))
    }
}

@Composable
private fun ObsahObrazovky(o: Obr) {
    when (o) {
            is Obr.Domu -> DomuObr()
            is Obr.DvaPanely -> DvaPanelyObr(o)
            is Obr.Hledani -> HledaniObr(o)
            is Obr.Rozbor -> RozborObr(o)
            is Obr.Archiv -> ArchivObr(o)
            is Obr.Editor -> EditorObr(o)
            is Obr.Moznosti -> MoznostiObr()
            is Obr.Slozka -> SlozkaObr(o)
            is Obr.Media -> MediaObr(o)
            is Obr.Seznam -> SeznamObr(o)
            is Obr.Aplikace -> AplikaceObr()
            is Obr.Kos -> KosObr()
            is Obr.Trezor -> TrezorObr()
            is Obr.NasSeznam -> NasSeznamObr()
            is Obr.Zalohy -> ZalohyObr()
            is Obr.KosNas -> KosNasObr(o)
            is Obr.Ulozit -> UlozitObr()
            is Obr.ZalohaUprava -> ZalohaUpravaObr(o)
            is Obr.Nas -> NasObr(o)
            is Obr.Zamek -> ZamekObr(o)
            is Obr.Prohlizec -> ProhlizecObr(o)
            is Obr.NasFotky -> NasFotkyObr(o)
            is Obr.HledaniNas -> HledaniNasObr(o)
            is Obr.TrezorFoto -> TrezorFotoObr(o)
    }
}

/** Před prvním přenosem jednou požádá o oznámení, v nich je průběh vidět i mimo aplikaci. */
@Composable
private fun OznameniPrenosu(bezi: Boolean) {
    if (Build.VERSION.SDK_INT < 33) return
    val ctx = LocalContext.current
    val zadost = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(bezi) {
        val p = ctx.getSharedPreferences("prenosy", android.content.Context.MODE_PRIVATE)
        if (bezi && !p.getBoolean("zadano", false)) {
            p.edit().putBoolean("zadano", true).apply()
            if (ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) runCatching { zadost.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
        }
    }
}

@Composable
private fun Povoleni() {
    val ctx = LocalContext.current
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(Icons.Filled.FolderOpen, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text("Přístup ke všem souborům", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text(
            "Aby správce viděl celé úložiště i SD kartu, povol mu v dalším okně „Povolit přístup ke správě všech souborů“.",
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = {
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + ctx.packageName))
            )
        }) { Text("Povolit přístup") }
    }
}
