@file:OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)

package cz.sperlich.soubory.ui

import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import android.os.FileObserver
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.sperlich.soubory.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private data class Radek(val f: File, val slozka: Boolean, val velikost: Long, val zmeneno: Long, val pocet: Int, val druh: Druh, val zamek: Boolean) {
    val popis
        get() = when {
            zamek -> "Zamčená složka • ${datumText(zmeneno)}"
            slozka && pocet < 0 -> datumText(zmeneno)
            slozka -> "${polozek(pocet)} • ${datumText(zmeneno)}"
            else -> "${velikost(velikost)} • ${datumText(zmeneno)}"
        }
}

private fun nactiSlozku(dir: File, skryte: Boolean, razeni: Razeni): List<Radek>? {
    val r = (dir.listFiles() ?: return null)
        .filter { skryte || !it.name.startsWith(".") }
        .map {
            // Všechny údaje jedním dotazem na disk místo tří.
            val a = runCatching { java.nio.file.Files.readAttributes(it.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java) }.getOrNull()
            val d = a?.isDirectory ?: it.isDirectory
            Radek(it, d, if (d) 0 else a?.size() ?: 0, a?.lastModifiedTime()?.toMillis() ?: 0, if (d) -1 else 0, if (d) Druh.SLOZKA else druhJmena(it.name), false)
        }
    val slozkyPrvni = compareBy<Radek> { !it.slozka }
    return r.sortedWith(
        when (razeni) {
            Razeni.NAZEV -> slozkyPrvni.thenBy(PRIROZENE) { it.f.name }
            Razeni.DATUM -> slozkyPrvni.thenByDescending { it.zmeneno }
            Razeni.VELIKOST -> slozkyPrvni.thenByDescending { it.velikost }.thenBy(PRIROZENE) { it.f.name }
        }
    )
}

/** Počty položek v podsložkách a zámky. Bývá to nejpomalejší část, proto se doplňují až do zobrazeného seznamu. */
private fun doplnSlozky(l: List<Radek>, skryte: Boolean) = l.map { r ->
    if (!r.slozka) r else r.f.list().orEmpty().let { j -> r.copy(pocet = j.count { n -> skryte || !n.startsWith(".") }, zamek = Zamek.SLOZKA in j && File(r.f, Zamek.SLOZKA).isDirectory) }
}

private val pametSlozek = PametSeznamu<List<Radek>>(40)

/** Hlásí změny ve složce, i když je udělá jiná aplikace. */
@Composable
private fun Hlidac(dir: File, zmena: () -> Unit) {
    LaunchedEffect(dir) {
        val kanal = Channel<Unit>(Channel.CONFLATED)
        val maska = FileObserver.CREATE or FileObserver.DELETE or FileObserver.MOVED_FROM or FileObserver.MOVED_TO or FileObserver.CLOSE_WRITE
        val h = object : FileObserver(dir, maska) {
            override fun onEvent(event: Int, path: String?) { kanal.trySend(Unit) }
        }
        try {
            h.startWatching()
            for (x in kanal) { delay(if (Prenosy.seznam.isEmpty()) 400 else 3000); if (!Prubeh.aktivni) zmena() }
        } finally {
            h.stopWatching()
        }
    }
}

/** [druhy] = složka v druhém panelu (jen v režimu dvou panelů), [aktivni] = tenhle panel reaguje na tlačítko Zpět. */
@Composable
/** [druhy] = kam kopíruje druhý panel, [umisteni] = přepínač úložiště, když je obrazovka panelem. */
fun SlozkaObr(o: Obr.Slozka, druhy: Cil? = null, aktivni: Boolean = true, umisteni: (@Composable () -> Unit)? = null) {
    val ctx = LocalContext.current
    var obnova by remember { mutableIntStateOf(0) }
    val skryte = Nastaveni.skryte
    val razeni = Nastaveni.razeni
    val mrizka = Nastaveni.mrizka
    val radky by produceState<Pair<File, List<Radek>?>?>(null, o.dir, obnova, Zmeny.verze, skryte, razeni) {
        val d = o.dir
        val klic = "${d.path}|$skryte|$razeni"
        val l = withContext(Dispatchers.IO) { nactiSlozku(d, skryte, razeni) }
        // Když už je něco vidět, počkat na úplná data, ať popisky neproblikávají.
        if (value?.first != d && pametSlozek[klic] == null) value = d to l
        val cely = l?.let { withContext(Dispatchers.IO) { doplnSlozky(it, skryte) } }
        if (cely != null) pametSlozek[klic] = cely else pametSlozek.zapomen(klic)
        value = d to cely
    }
    val r = radky?.takeIf { it.first == o.dir } ?: remember(o.dir, skryte, razeni) { pametSlozek["${o.dir.path}|$skryte|$razeni"]?.let { o.dir to it } }
    var dialog by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var pridat by remember { mutableStateOf(false) }
    val vybrane = o.vybrane
    val vlozit = rememberVlozit(Cil.Lok(o.dir))
    Hlidac(o.dir) { obnova++ }
    ZapisCestu(o.dir.takeIf { it != o.koren }?.absolutePath)

    val nabidka = remember { mutableStateOf(false) }
    fun jdi(d: File) {
        o.posledni[o.dir.absolutePath] = if (mrizka) o.stavMrizky.firstVisibleItemIndex else o.stav.firstVisibleItemIndex
        o.historie.odchod(o.dir, d); o.dir = d
    }
    LaunchedEffect(o.dir, r != null) {
        if (r != null && o.posledniDir != o.dir) {
            if (o.posledniDir != null) o.posledni.remove(o.dir.absolutePath).let { i -> o.stav.scrollToItem(i ?: 0); o.stavMrizky.scrollToItem(i ?: 0) }
            o.posledniDir = o.dir
        }
    }
    BackHandler(aktivni && (vybrane.isNotEmpty() || !o.historie.prazdna)) {
        if (vybrane.isNotEmpty()) vybrane.clear() else o.historie.zpet()?.let { o.dir = it }
    }
    // Co mezitím ze složky zmizelo, nesmí zůstat neviditelně vybrané.
    LaunchedEffect(radky) {
        val l = radky?.takeIf { it.first == o.dir }?.second ?: return@LaunchedEffect
        if (vybrane.isNotEmpty()) { val s = l.mapTo(HashSet()) { it.f }; vybrane.retainAll(s) }
    }
    fun prepni(f: File) { if (f in vybrane) vybrane.remove(f) else vybrane.add(f) }
    fun otevriRadek(x: Radek) {
        when {
            vybrane.isNotEmpty() -> prepni(x.f)
            x.zamek || (x.slozka && File(x.f, Zamek.SLOZKA).isDirectory) -> Nav.jdi(Obr.Zamek(Misto.Lok(x.f)))
            x.slozka -> jdi(x.f)
            else -> otevriSoubor(ctx, x.f, r?.second.orEmpty().filter { !it.slozka }.map { it.f })
        }
    }

    Scaffold(
        topBar = {
            Column {
                if (vybrane.isEmpty()) Lista(
                    if (o.dir == o.koren) o.nazev else o.dir.name,
                    r?.second?.let { l -> polozek(l.size) }
                ) {
                    umisteni?.invoke()
                    if (umisteni == null) IconButton(onClick = { Nav.jdi(Obr.Hledani(o.dir, if (o.dir == o.koren) o.nazev else o.dir.name)) }) {
                        Icon(Icons.Filled.Search, "Hledat v této složce")
                    }
                    if (o.dir != o.koren) Hvezdicka(o.dir.absolutePath)
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Další") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text(if (mrizka) "Zobrazit jako seznam" else "Zobrazit jako mřížku") },
                                leadingIcon = { Icon(if (mrizka) Icons.AutoMirrored.Filled.ViewList else Icons.Filled.GridView, null) },
                                onClick = { menu = false; Nastaveni.mrizka = !mrizka }
                            )
                            HorizontalDivider()
                            PolozkyRazeni { menu = false }
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("Oblíbené a poslední cesty") }, onClick = { menu = false; Menu.otevrit(1) })
                            if (umisteni == null) DropdownMenuItem(text = { Text("Dva panely") }, onClick = {
                                menu = false; Nav.jdi(Obr.DvaPanely(Obr.Slozka(o.koren, o.nazev, o.dir), druhyPanel()))
                            })
                            DropdownMenuItem(text = { Text("Co tu zabírá místo") }, onClick = { menu = false; Nav.jdi(Obr.Rozbor(o.dir)) })
                        }
                    }
                } else VyberLista(vybrane.size, { vybrane.clear() }, {
                    vybrane.clear(); r?.second?.let { l -> vybrane.addAll(l.map { it.f }) }
                }, {
                    val z = r?.second.orEmpty().map { it.f }.filter { it !in vybrane }; vybrane.clear(); vybrane.addAll(z)
                }, r?.second?.filter { it.f in vybrane }?.let { l -> popisVyberu(l.count { it.slozka }, l.sumOf { it.velikost }) })
                if (vybrane.isEmpty() && o.dir != o.koren) {
                    val casti = generateSequence(o.dir) { if (it == o.koren) null else it.parentFile }.toList().asReversed()
                    Drobky(casti.map { d -> (if (d == o.koren) o.nazev else d.name) to { jdi(d) } }, domu = umisteni == null)
                }
            }
        },
        bottomBar = {
            if (vybrane.isNotEmpty()) AkceLista(vybrane.toList(), { vybrane.clear(); obnova++ }, prejmenovat = true, druhy = druhy, nabidka = nabidka)
            else SchrankaLista(if (o.dir == o.koren) o.nazev else o.dir.name, r?.second != null, { dialog = "slozka" }, vlozit)
        },
        floatingActionButton = {
            if (vybrane.isEmpty() && Schranka.polozky.isEmpty()) Box {
                FloatingActionButton(onClick = { pridat = true }) { Icon(Icons.Filled.Add, "Vytvořit") }
                DropdownMenu(expanded = pridat, onDismissRequest = { pridat = false }) {
                    DropdownMenuItem(text = { Text("Nová složka") }, leadingIcon = { Icon(Icons.Filled.CreateNewFolder, null) }, onClick = { pridat = false; dialog = "slozka" })
                    DropdownMenuItem(text = { Text("Nový textový soubor") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.NoteAdd, null) }, onClick = { pridat = false; dialog = "text" })
                }
            }
        }
    ) { pad ->
        val l = r?.second
        val spodek = PaddingValues(bottom = 96.dp)
        val klice = remember(l) { l.orEmpty().map { it.f.name } }
        val podleJmena = remember(l) { l.orEmpty().associate { (it.f.name as Any) to it.f } }
        when {
            r == null -> Nacitani(pad)
            l == null -> Prazdne(pad, "Tuhle složku systém nedovolí otevřít")
            l.isEmpty() -> Prazdne(pad, "Prázdná složka")
            mrizka -> LazyVerticalGrid(
                GridCells.Adaptive(104.dp), Modifier.padding(pad).fillMaxSize().vyberTahem(o.stavMrizky, klice, { podleJmena[it] }, vybrane, 8.dp) { nabidka.value = true }, state = o.stavMrizky,
                contentPadding = PaddingValues(8.dp, 8.dp, 8.dp, 96.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(l, key = { it.f.name }) { x -> Bunka(x, x.f in vybrane, vybrane.isNotEmpty(), { otevriRadek(x) }, { prepni(x.f) }) }
            }
            else -> LazyColumn(Modifier.padding(pad).fillMaxSize().vyberTahem(o.stav, klice, { podleJmena[it] }, vybrane) { nabidka.value = true }, state = o.stav, contentPadding = spodek) {
                items(l, key = { it.f.name }) { x ->
                    RadekSouboru(x.f.name, x.popis, x.f in vybrane, { otevriRadek(x) }, { prepni(x.f) }, rezim = vybrane.isNotEmpty(), tahem = true) {
                        if (x.zamek) IkonaZamku(Modifier.fillMaxSize()) else NahledSouboru(x.f, x.druh, razitko = x.zmeneno + x.velikost)
                    }
                }
            }
        }
    }

    when (dialog) {
        "slozka" -> TextDialog("Nová složka", "", ok = { jmeno ->
            dialog = null
            AppScope.launch {
                val ok = withContext(Dispatchers.IO) { File(o.dir, jmeno).mkdir() }
                if (!ok) zprava(ctx, "Složku nejde vytvořit, možná už existuje") else if (Schranka.polozky.isNotEmpty()) jdi(File(o.dir, jmeno)) else obnova++
            }
        }, zrusit = { dialog = null })
        "text" -> TextDialog("Nový textový soubor", "Poznámka.txt", ok = { jmeno ->
            dialog = null
            val f = File(o.dir, if ('.' in jmeno) jmeno else "$jmeno.txt")
            AppScope.launch {
                val ok = withContext(Dispatchers.IO) { runCatching { f.createNewFile() }.getOrDefault(false) }
                if (!ok) zprava(ctx, "Soubor nejde vytvořit, možná už existuje") else { Zmeny.nahlas(); Nav.jdi(Obr.Editor(f)) }
            }
        }, zrusit = { dialog = null })
    }
}

/** „2 složky • soubory 14 MB“ */
fun popisVyberu(slozek: Int, bajtu: Long) = listOfNotNull(
    if (slozek == 0) null else if (slozek == 1) "1 složka" else if (slozek < 5) "$slozek složky" else "$slozek složek",
    if (bajtu > 0) "soubory ${velikost(bajtu)}" else null
).joinToString(" • ").ifEmpty { null }

@Composable
fun PolozkyRazeni(zavri: () -> Unit) {
    Razeni.entries.forEach { x ->
        DropdownMenuItem(
            text = { Text(x.popis) }, trailingIcon = { if (Nastaveni.razeni == x) Icon(Icons.Filled.Check, "Vybráno") },
            onClick = { Nastaveni.razeni = x; zavri() }
        )
    }
    DropdownMenuItem(
        text = { Text("Skryté soubory") }, trailingIcon = { if (Nastaveni.skryte) Icon(Icons.Filled.Check, "Zapnuto") },
        onClick = { Nastaveni.skryte = !Nastaveni.skryte; zavri() }
    )
}

@Composable
private fun Bunka(x: Radek, vybrano: Boolean, rezim: Boolean, klik: () -> Unit, dlouze: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(16.dp))
            .background(if (vybrano) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable(onClick = klik).semantics { selected = vybrano; onLongClick("Vybrat") { dlouze(); true } }.padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.15f), contentAlignment = Alignment.Center) {
            if (x.zamek) IkonaZamku(Modifier.fillMaxSize(), velka = true) else NahledSouboru(x.f, x.druh, Modifier.fillMaxSize(), velka = true, razitko = x.zmeneno + x.velikost)
            if (vybrano || rezim) Icon(
                if (vybrano) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked, if (vybrano) "Vybráno" else null,
                Modifier.align(Alignment.TopEnd).padding(4.dp), tint = if (vybrano) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
            )
        }
        Text(
            x.f.name, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, minLines = 2, maxLines = 2,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp)
        )
    }
}

/** Otevře soubor tím nejlepším, co aplikace umí; [vedle] jsou soubory pro listování fotkami. */
fun otevriSoubor(ctx: android.content.Context, f: File, vedle: List<File> = listOf(f)) {
    when {
        jeMedium(f.name) -> {
            val media = vedle.filter { jeMedium(it.name) }.ifEmpty { listOf(f) }
            Nav.jdi(Obr.Prohlizec(media, media.indexOf(f).coerceAtLeast(0)))
        }
        pripona(f.name) == "zip" -> Nav.jdi(Obr.Archiv(f))
        jeText(f.name) && f.length() <= 1L shl 20 -> Nav.jdi(Obr.Editor(f))
        else -> otevrit(ctx, f)
    }
}

/** Vedle telefonu dává největší smysl NAS; když žádný není, Stažené. */
fun druhyPanel(): Obr = PripojeniUloziste.seznam.firstOrNull()?.let { Obr.Nas(it) } ?: Obr.Slozka(Uloziste.stazene(), "Stažené")

/** Přepne panel na jiné úložiště. */
@Composable
private fun Umisteni(zmen: (Obr) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.Storage, "Jiné úložiště v panelu") }
        DropdownMenu(menu, { menu = false }) {
            posledniData.svazky.forEach { s -> DropdownMenuItem({ Text(s.nazev) }, { menu = false; zmen(Obr.Slozka(s.cesta, s.nazev)) }) }
            DropdownMenuItem({ Text("Stažené") }, { menu = false; zmen(Obr.Slozka(Uloziste.stazene(), "Stažené")) })
            PripojeniUloziste.seznam.forEach { p -> DropdownMenuItem({ Text("NAS ${p.nazev}") }, { menu = false; zmen(Obr.Nas(p)) }) }
        }
    }
}

/** Dva panely, každý v telefonu nebo na NAS: na šířku vedle sebe, na výšku se mezi nimi přejíždí prstem. */
@Composable
fun DvaPanelyObr(o: Obr.DvaPanely) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) {
        if (posledniData.svazky.isEmpty()) withContext(Dispatchers.IO) { Uloziste.svazky(ctx) }.let { if (it.isNotEmpty()) posledniData = posledniData.copy(svazky = it) }
    }
    fun nazev(p: Obr) = when (p) {
        is Obr.Slozka -> if (p.dir == p.koren) p.nazev else p.dir.name
        is Obr.Nas -> "NAS › " + (p.dir?.trimEnd('/')?.substringAfterLast('/')?.let { Nas.nazev(it) }?.ifEmpty { null } ?: p.p.nazev)
        else -> ""
    }
    val panel: @Composable (Int, Boolean) -> Unit = { i, aktivni ->
        val p = if (i == 0) o.levy else o.pravy
        val druhy = cilPanelu(if (i == 0) o.pravy else o.levy)
        val umisteni: @Composable () -> Unit = { Umisteni { if (i == 0) o.levy = it else o.pravy = it } }
        key(p) {
            when (p) {
                is Obr.Slozka -> SlozkaObr(p, druhy, aktivni, umisteni)
                is Obr.Nas -> NasObr(p, druhy, aktivni, umisteni)
                else -> {}
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= 600.dp) Row(Modifier.fillMaxSize()) {
            for (i in 0..1) {
                if (i == 1) VerticalDivider()
                Box(Modifier.weight(1f).pointerInput(i) {
                    awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); o.aktivni = i } }
                }) { panel(i, o.aktivni == i) }
            }
        } else {
            val scope = rememberCoroutineScope()
            val stav = rememberPagerState(o.aktivni) { 2 }
            LaunchedEffect(stav.currentPage) { o.aktivni = stav.currentPage }
            Column(Modifier.fillMaxSize()) {
                HorizontalPager(stav, Modifier.weight(1f).consumeWindowInsets(WindowInsets.navigationBars), beyondViewportPageCount = 1) { i -> panel(i, stav.currentPage == i) }
                Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                    TabRow(stav.currentPage, Modifier.navigationBarsPadding(), containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                        listOf(o.levy, o.pravy).forEachIndexed { i, p ->
                            Tab(stav.currentPage == i, { scope.launch { stav.animateScrollToPage(i) } }, text = {
                                Text((if (i == 0) "Vlevo: " else "Vpravo: ") + nazev(p), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            })
                        }
                    }
                }
            }
        }
    }
}
