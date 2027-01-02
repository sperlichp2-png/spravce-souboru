@file:OptIn(ExperimentalMaterial3Api::class)

package cz.sperlich.soubory.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.sperlich.soubory.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/** Složky, do kterých hledání a rozbor nelezou: koš, trezor a obsah zamčených složek. */
private val VYNECHAT = setOf(".Kos_Spravce", ".TrezorSpravce", Zamek.SLOZKA, ".thumbnails")

private suspend fun projdi(koren: File, skryte: Boolean, soubor: suspend (File) -> Boolean) {
    val fronta = ArrayDeque(listOf(koren))
    while (fronta.isNotEmpty()) {
        if (!coroutineContext.isActive) return
        for (f in fronta.removeFirst().listFiles() ?: continue) {
            if (f.name in VYNECHAT || (!skryte && f.name.startsWith("."))) continue
            if (!soubor(f)) return
            if (f.isDirectory) fronta += f
        }
    }
}

// ---------- hledání ----------

enum class FiltrHledani(val popis: String, val druh: Druh?) {
    VSE("Vše", null), SLOZKY("Složky", Druh.SLOZKA), OBRAZKY("Obrázky", Druh.OBRAZEK), VIDEA("Videa", Druh.VIDEO), AUDIO("Audio", Druh.AUDIO),
    DOKUMENTY("Dokumenty", Druh.DOKUMENT), ARCHIVY("Archivy", Druh.ARCHIV), APK("APK", Druh.APK)
}

private const val MAX_NALEZU = 1000

@Composable
fun HledaniObr(o: Obr.Hledani) {
    val ctx = LocalContext.current
    val focus = remember { FocusRequester() }
    val fm = LocalFocusManager.current
    val vybrane = o.vybrane
    var hleda by remember { mutableStateOf(false) }
    val nalezy by produceState<List<File>?>(o.nalezy, o.text, o.filtr, o.velke, o.nove, Nastaveni.skryte, Zmeny.verze) {
        if (o.text.isBlank() && o.filtr == FiltrHledani.VSE && !o.velke && !o.nove) { value = null; hleda = false; return@produceState }
        hleda = true
        delay(300)
        val slova = prosty(o.text).split(' ').filter { it.isNotBlank() }
        val od = System.currentTimeMillis() - 7 * 86_400_000L
        val out = ArrayList<File>()
        withContext(Dispatchers.IO) {
            projdi(o.koren, Nastaveni.skryte) { f ->
                val d = f.isDirectory
                val j = prosty(f.name)
                if (slova.all { it in j } && (o.filtr.druh == null || o.filtr.druh == (if (d) Druh.SLOZKA else druhJmena(f.name))) &&
                    (!o.velke || (!d && f.length() >= 100L shl 20)) && (!o.nove || (!d && f.lastModified() >= od))
                ) {
                    out += f
                    if (out.size % 40 == 0) { val kopie = out.toList(); withContext(Dispatchers.Main) { value = kopie } }
                }
                out.size < MAX_NALEZU
            }
        }
        value = out.toList()
        o.nalezy = value
        hleda = false
    }
    LaunchedEffect(Unit) { if (o.text.isEmpty()) runCatching { focus.requestFocus() } }
    BackHandler(vybrane.isNotEmpty()) { vybrane.clear() }
    val nabidka = remember { mutableStateOf(false) }
    fun prepni(f: File) { if (f in vybrane) vybrane.remove(f) else vybrane.add(f) }

    Scaffold(
        topBar = {
            Column {
                if (vybrane.isEmpty()) Lista(
                    titulekObsah = {
                        BasicTextField(
                            o.text, { o.text = it }, singleLine = true,
                            textStyle = MaterialTheme.typography.titleMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions { fm.clearFocus() },
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                            decorationBox = { pole ->
                                if (o.text.isEmpty()) Text("Hledat: ${o.nazev}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                                pole()
                            }
                        )
                    }
                ) { if (o.text.isNotEmpty()) IconButton(onClick = { o.text = "" }) { Icon(Icons.Filled.Close, "Smazat text") } }
                else VyberLista(vybrane.size, { vybrane.clear() }, { vybrane.clear(); vybrane.addAll(nalezy.orEmpty()) }, { val z = nalezy.orEmpty().filter { it !in vybrane }; vybrane.clear(); vybrane.addAll(z) })
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FiltrHledani.entries.forEach { f -> FilterChip(o.filtr == f, { o.filtr = f }, label = { Text(f.popis) }) }
                    FilterChip(o.velke, { o.velke = !o.velke }, label = { Text("Nad 100 MB") })
                    FilterChip(o.nove, { o.nove = !o.nove }, label = { Text("Posledních 7 dní") })
                }
                if (hleda) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp)) else Spacer(Modifier.height(2.dp))
            }
        },
        bottomBar = { if (vybrane.isNotEmpty()) AkceLista(vybrane.toList(), { vybrane.clear() }, prejmenovat = true, nabidka = nabidka) }
    ) { pad ->
        val n = nalezy
        when {
            n == null -> Prazdne(pad, "Piš část názvu. Na háčcích, čárkách ani velikosti písmen nezáleží.")
            n.isEmpty() -> if (!hleda) Prazdne(pad, "Nic jsem nenašel")
            else -> LazyColumn(
                Modifier.padding(pad).fillMaxSize().vyberTahem(o.stav, remember(n) { n.map { it.path } }, { k -> n.firstOrNull { it.path == k } }, vybrane) { nabidka.value = true },
                state = o.stav, contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                item {
                    Text(
                        if (n.size >= MAX_NALEZU) "Prvních $MAX_NALEZU nálezů, upřesni hledání" else "Nalezeno: ${n.size}",
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp, 8.dp)
                    )
                }
                items(n, key = { it.path }) { f ->
                    val d = f.isDirectory
                    val cesta = f.parentFile?.path?.removePrefix(o.koren.path)?.trim('/').orEmpty().ifEmpty { o.nazev }
                    RadekSouboru(f.name, if (d) cesta else "${velikost(f.length())} • $cesta", f in vybrane, klik = {
                        when {
                            vybrane.isNotEmpty() -> prepni(f)
                            d -> Nav.jdi(Obr.Slozka(o.koren, o.nazev, f))
                            else -> otevriSoubor(ctx, f)
                        }
                    }, dlouze = { prepni(f) }, rezim = vybrane.isNotEmpty(), tahem = true) { NahledSouboru(f, if (d) Druh.SLOZKA else druhJmena(f.name)) }
                }
            }
        }
    }
}

// ---------- rozbor místa ----------

private class VelikostSlozky(val f: File, val velikost: Long, val slozka: Boolean)

@Composable
fun RozborObr(o: Obr.Rozbor) {
    val vybrane = o.vybrane
    BackHandler(vybrane.isNotEmpty() || (o.zalozka == 0 && o.dir != o.koren)) {
        if (vybrane.isNotEmpty()) vybrane.clear() else o.dir = o.dir.parentFile ?: o.koren
    }
    Scaffold(
        topBar = {
            Column {
                if (vybrane.isEmpty()) Lista("Uvolnit místo", if (o.koren.name == "0") "Celé úložiště" else o.koren.name)
                else VyberLista(vybrane.size, { vybrane.clear() }) {}
                TabRow(o.zalozka) {
                    listOf("Složky", "Velké soubory", "Duplicity").forEachIndexed { i, t ->
                        Tab(o.zalozka == i, { vybrane.clear(); o.zalozka = i }, text = { Text(t, maxLines = 1) })
                    }
                }
            }
        },
        bottomBar = { if (vybrane.isNotEmpty()) AkceLista(vybrane.toList(), { vybrane.clear() }) }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (o.zalozka) {
                0 -> RozborSlozky(o)
                1 -> VelkeSoubory(o)
                else -> Duplicity(o)
            }
        }
    }
}

@Composable
private fun RozborSlozky(o: Obr.Rozbor) {
    val data by produceState<Pair<File, List<VelikostSlozky>>?>(null, o.dir, Zmeny.verze) {
        val d = o.dir
        value = d to withContext(Dispatchers.IO) {
            d.listFiles().orEmpty().map { VelikostSlozky(it, Soubory.velikostStromu(it), it.isDirectory) }.filter { it.velikost > 0 }.sortedByDescending { it.velikost }
        }
    }
    val l = data?.takeIf { it.first == o.dir }?.second
    val celkem = l?.sumOf { it.velikost } ?: 0
    Column(Modifier.fillMaxSize()) {
        if (o.dir != o.koren) Drobky(
            generateSequence(o.dir) { if (it == o.koren) null else it.parentFile }.toList().asReversed()
                .map { d -> (if (d == o.koren) "Vše" else d.name) to { o.dir = d } }
        )
        when {
            l == null -> Nacitani(PaddingValues())
            l.isEmpty() -> Prazdne(PaddingValues(), "Nic tu místo nezabírá")
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(l, key = { it.f.path }) { x ->
                    Column(
                        Modifier.fillMaxWidth().clickable(enabled = x.slozka) { o.dir = x.f }.padding(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IkonaDruhu(if (x.slozka) Druh.SLOZKA else druhJmena(x.f.name), Modifier.size(36.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(
                                when (x.f.name) { ".Kos_Spravce" -> "Koš"; ".TrezorSpravce" -> "Trezor"; else -> x.f.name },
                                Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                            Text(velikost(x.velikost), style = MaterialTheme.typography.labelLarge)
                        }
                        Spacer(Modifier.height(6.dp))
                        Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth(x.velikost.toFloat() / celkem.coerceAtLeast(1)).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RadekVyberu(f: File, vybrano: Boolean, prepni: () -> Unit) {
    val ctx = LocalContext.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            RadekSouboru(f.name, "${velikost(f.length())} • ${f.parentFile?.name} • ${datumText(f.lastModified())}", vybrano, { otevriSoubor(ctx, f) }, prepni, fajfka = false) {
                NahledSouboru(f, druhJmena(f.name))
            }
        }
        Checkbox(vybrano, { prepni() }, Modifier.padding(end = 8.dp))
    }
}

@Composable
private fun VelkeSoubory(o: Obr.Rozbor) {
    val data by produceState<List<File>?>(null, o.koren, Zmeny.verze) {
        val l = ArrayList<Pair<File, Long>>()
        withContext(Dispatchers.IO) { projdi(o.koren, true) { f -> if (f.isFile && f.length() >= 20L shl 20) l += f to f.length(); true } }
        value = l.sortedByDescending { it.second }.take(300).map { it.first }
    }
    val l = data
    when {
        l == null -> Nacitani(PaddingValues())
        l.isEmpty() -> Prazdne(PaddingValues(), "Žádný soubor nemá přes 20 MB")
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(l, key = { it.path }) { f -> RadekVyberu(f, f in o.vybrane) { if (f in o.vybrane) o.vybrane.remove(f) else o.vybrane.add(f) } }
        }
    }
}

@Composable
private fun Duplicity(o: Obr.Rozbor) {
    var podil by remember { mutableFloatStateOf(0f) }
    val data by produceState<List<List<File>>?>(null, o.koren, Zmeny.verze) {
        value = null
        val ctxk = coroutineContext
        val l = ArrayList<File>()
        value = withContext(Dispatchers.IO) {
            projdi(o.koren, false) { f -> if (f.isFile && f.length() >= 50_000) l += f; true }
            duplicity(l) { h, c -> if (!ctxk.isActive) throw CancellationException(); podil = if (c > 0) h.toFloat() / c else 0f }
        }
    }
    val l = data
    when {
        l == null -> Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            LinearProgressIndicator(progress = { podil }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(16.dp))
            Text("Porovnávám obsah souborů. Může to trvat i několik minut.")
        }
        l.isEmpty() -> Prazdne(PaddingValues(), "Žádné duplicity nad 50 kB")
        else -> {
            val navic = l.sumOf { g -> g[0].length() * (g.size - 1) }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                item {
                    Column(Modifier.padding(16.dp)) {
                        Text("Kopie navíc zabírají ${velikost(navic)}", style = MaterialTheme.typography.titleMedium)
                        Text("Shoda je ověřená podle celého obsahu. Nejstarší soubor z každé skupiny zůstane nevybraný.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        FilledTonalButton(onClick = { o.vybrane.clear(); l.forEach { g -> o.vybrane.addAll(g.drop(1)) } }) { Text("Vybrat kopie navíc") }
                    }
                }
                l.forEach { g ->
                    item(key = "g" + g[0].path) {
                        Text(
                            "${g.size}× ${velikost(g[0].length())}", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(16.dp, 14.dp, 16.dp, 2.dp)
                        )
                    }
                    items(g, key = { it.path }) { f ->
                        RadekVyberu(f, f in o.vybrane) {
                            // Poslední zbylou kopii tady vybrat nejde, aby nešlo omylem smazat všechny.
                            if (f in o.vybrane) o.vybrane.remove(f) else if (g.count { it !in o.vybrane } > 1) o.vybrane.add(f)
                        }
                    }
                }
            }
        }
    }
}

// ---------- archiv ----------

@Composable
fun ArchivObr(o: Obr.Archiv) {
    val ctx = LocalContext.current
    var l by remember { mutableStateOf<List<PolArchivu>?>(null) }
    var chyba by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(o.f) {
        withContext(Dispatchers.IO) {
            try { l = Archiv.seznam(o.f) } catch (e: Exception) { chyba = chybaText(e) }
        }
    }
    Scaffold(
        topBar = { Lista(o.f.name, l?.let { "Souborů: ${it.count { p -> !p.slozka }} • rozbalené ${velikost(it.sumOf { p -> p.velikost })}" }) },
        floatingActionButton = {
            if (!l.isNullOrEmpty()) ExtendedFloatingActionButton(
                onClick = {
                    AppScope.launch {
                        val d = sPrubehem(ctx, "Rozbaluji…") {
                            Archiv.rozbal(o.f, o.f.parentFile!!, o.f.nameWithoutExtension) { h, c -> Prubeh.krok(h, c) }.also { Soubory.ohlasit(ctx, listOf(it)) }
                        }
                        Zmeny.nahlas()
                        if (d != null) { Nav.zasobnik.remove(o); Nav.jdi(Obr.Slozka(d, d.name)) }
                    }
                },
                icon = { Icon(Icons.Filled.Unarchive, "Rozbalit do složky") }, text = { Text("Rozbalit do složky") }
            )
        }
    ) { pad ->
        val sez = l
        val ch = chyba
        when {
            ch != null -> Prazdne(pad, ch)
            sez == null -> Nacitani(pad)
            sez.isEmpty() -> Prazdne(pad, "Archiv je prázdný")
            else -> LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                items(sez.filter { !it.slozka }) { p ->
                    val jm = p.cesta.substringAfterLast('/')
                    val dir = p.cesta.substringBeforeLast('/', "")
                    RadekSouboru(jm, velikost(p.velikost) + if (dir.isEmpty()) "" else " • $dir", false, {}, {}) { IkonaDruhu(druhJmena(jm), Modifier.fillMaxSize()) }
                }
            }
        }
    }
}

// ---------- editor ----------

@Composable
fun EditorObr(o: Obr.Editor) {
    val ctx = LocalContext.current
    var puvodni by remember { mutableStateOf<TextSouboru?>(null) }
    var text by remember { mutableStateOf("") }
    var chyba by remember { mutableStateOf<String?>(null) }
    var zahodit by remember { mutableStateOf(false) }
    val zmeneno = puvodni != null && text != puvodni!!.text
    LaunchedEffect(o.f) {
        withContext(Dispatchers.IO) { runCatching { nactiText(o.f) } }
            .onSuccess { puvodni = it; text = o.rozepsano ?: it.text }.onFailure { chyba = it.message ?: "Soubor nejde otevřít" }
    }
    fun zpet() { if (zmeneno) zahodit = true else Nav.zpet() }
    BackHandler { zpet() }
    Scaffold(topBar = {
        Lista(o.f.name, if (zmeneno) "Neuloženo" else puvodni?.kodovani?.name(), zpet = { zpet() }) {
            IconButton(enabled = zmeneno, onClick = {
                AppScope.launch {
                    withContext(Dispatchers.IO) { runCatching { ulozText(o.f, text, puvodni); nactiText(o.f) } }
                        .onSuccess { puvodni = it; o.rozepsano = null; Zmeny.nahlas(); Oznameni.ukaz("Uloženo") }
                        .onFailure { zprava(ctx, it.message ?: "Uložení se nepodařilo") }
                }
            }) { Icon(Icons.Filled.Save, "Uložit") }
            IconButton(onClick = { otevrit(ctx, o.f, vyber = true) }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, "Otevřít v…") }
        }
    }) { pad ->
        when {
            chyba != null -> Prazdne(pad, chyba!!)
            puvodni == null -> Nacitani(pad)
            else -> BasicTextField(
                text, { text = it; o.rozepsano = it },
                Modifier.padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface, fontFamily = FontFamily.Monospace),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary)
            )
        }
    }
    if (zahodit) Potvrzeni("Zahodit změny?", "Úpravy v souboru ${o.f.name} nejsou uložené.", "Zahodit", ok = { zahodit = false; o.rozepsano = null; Nav.zpet() }, zrusit = { zahodit = false })
}

// ---------- nastavení ----------

@Composable
fun MoznostiObr() {
    val ctx = LocalContext.current
    Scaffold(topBar = { Lista("Nastavení") }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Vzhled", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Vzhled.entries.forEach { v -> FilterChip(Nastaveni.vzhled == v, { Nastaveni.vzhled = v }, label = { Text(v.popis) }) }
            }
            if (android.os.Build.VERSION.SDK_INT >= 31) Prepinac("Barvy podle tapety", "Místo barev aplikace", Nastaveni.tapeta) { Nastaveni.tapeta = it }
            Spacer(Modifier.height(8.dp))
            Text("Soubory", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Prepinac("Zobrazit jako mřížku", "Větší náhledy", Nastaveni.mrizka) { Nastaveni.mrizka = it }
            Prepinac("Zobrazit skryté soubory", "Jména začínající tečkou", Nastaveni.skryte) { Nastaveni.skryte = it }
            Spacer(Modifier.height(8.dp))
            Text("O aplikaci", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Text("Správce souborů ${verzeAplikace(ctx)}", style = MaterialTheme.typography.bodyLarge)
            AktualizaceKarta()
            Text(
                "Aplikace se připojuje jen k NAS, který si přidáš, a na GitHub, když dáš zkontrolovat aktualizaci. Nic neměří a nikam neposílá.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun AktualizaceKarta() {
    val ctx = LocalContext.current
    val moje = remember { Aktualizace.mojeCislo(ctx) }
    var hledam by remember { mutableStateOf(false) }
    var stav by remember { mutableStateOf<String?>(null) }
    var nova by remember { mutableStateOf<Aktualizace.Verze?>(null) }
    var soubor by remember { mutableStateOf<File?>(null) }
    val scope = rememberCoroutineScope()
    val n = nova
    if (n == null) FilledTonalButton(enabled = !hledam, modifier = Modifier.fillMaxWidth(), onClick = {
        hledam = true; stav = null
        scope.launch {
            try {
                val v = withContext(Dispatchers.IO) { Aktualizace.zjisti() }
                if (v.cislo > moje) nova = v else stav = "Máš nejnovější verzi."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                stav = e.message ?: "Kontrola se nepovedla"
            } finally {
                hledam = false
            }
        }
    }) { Text(if (hledam) "Zjišťuji…" else "Zkontrolovat aktualizaci") }
    else Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Je tu nová verze ${n.cislo}", style = MaterialTheme.typography.titleMedium)
            if (n.novinky.isNotEmpty()) Text(n.novinky, style = MaterialTheme.typography.bodyMedium)
            Button(enabled = !Prubeh.aktivni && Prenosy.seznam.isEmpty(), modifier = Modifier.fillMaxWidth(), onClick = {
                // Instalace aplikaci ukončí, proto se nespouští během kopírování (tlačítko je pak vypnuté).
                AppScope.launch {
                    val f = soubor?.takeIf { it.exists() } ?: sPrubehem(ctx, "Stahuji verzi ${n.cislo}") { Aktualizace.stahni(ctx, n) } ?: return@launch
                    soubor = f
                    Aktualizace.instaluj(ctx, f)
                }
            }) { Text(if (soubor != null) "Nainstalovat" else "Aktualizovat (${velikost(n.velikost)})") }
        }
    }
    stav?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
}

@Composable
internal fun Prepinac(nazev: String, popis: String, stav: Boolean, zmena: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).toggleable(stav, role = Role.Switch, onValueChange = zmena).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(nazev, style = MaterialTheme.typography.bodyLarge)
            Text(popis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(stav, null)
    }
}
