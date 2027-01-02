package cz.sperlich.soubory.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.sperlich.soubory.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

@Composable
fun NasSeznamObr() {
    val ctx = LocalContext.current
    var upravit by remember { mutableStateOf<Pripojeni?>(null) }
    var novy by remember { mutableStateOf(false) }
    val seznam = PripojeniUloziste.seznam
    Scaffold(
        topBar = { Lista("NAS – síťové disky", "SFTP") },
        floatingActionButton = {
            FloatingActionButton(onClick = { novy = true }) { Icon(Icons.Filled.Add, "Přidat připojení") }
        }
    ) { pad ->
        if (seznam.isEmpty()) {
            Prazdne(pad, "Zatím žádné připojení.\nTlačítkem + přidej svůj NAS (Raspberry Pi s OMV).")
        } else LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            items(seznam, key = { it.id }) { p ->
                ListItem(
                    headlineContent = { Text(p.nazev) },
                    supportingContent = { Text("${p.uzivatel}@${p.host}:${p.port}" + if (p.slozka.isNotBlank()) "  ${p.slozka}" else "") },
                    leadingContent = { Icon(Icons.Filled.Dns, null, tint = MaterialTheme.colorScheme.primary) },
                    trailingContent = { IconButton(onClick = { upravit = p }) { Icon(Icons.Filled.Edit, "Upravit") } },
                    modifier = Modifier.clickable { Nav.jdi(Obr.Nas(p)) }
                )
            }
        }
    }
    if (novy || upravit != null) {
        PripojeniDialog(upravit, zavrit = { novy = false; upravit = null }) { p ->
            PripojeniUloziste.ulozit(ctx, p)
            novy = false; upravit = null
        }
    }
}

@Composable
private fun PripojeniDialog(puvodni: Pripojeni?, zavrit: () -> Unit, ulozit: (Pripojeni) -> Unit) {
    val ctx = LocalContext.current
    var nazev by remember { mutableStateOf(puvodni?.nazev ?: "NAS") }
    var host by remember { mutableStateOf(puvodni?.host ?: "") }
    var port by remember { mutableStateOf((puvodni?.port ?: 22).toString()) }
    var uzivatel by remember { mutableStateOf(puvodni?.uzivatel ?: "") }
    var heslo by remember { mutableStateOf(puvodni?.heslo ?: "") }
    var slozka by remember { mutableStateOf(puvodni?.slozka ?: "") }
    var smazat by remember { mutableStateOf(false) }
    val platne = host.isNotBlank() && uzivatel.isNotBlank() && port.toIntOrNull() != null

    AlertDialog(
        onDismissRequest = zavrit,
        title = { Text(if (puvodni == null) "Nové připojení" else "Upravit připojení") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(nazev, { nazev = it }, label = { Text("Název") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    host, { host = it.trim() }, label = { Text("Adresa (IP Raspberry Pi)") }, singleLine = true,
                    placeholder = { Text("192.168.1.50") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    port, { port = it.filter(Char::isDigit) }, label = { Text("Port") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(uzivatel, { uzivatel = it.trim() }, label = { Text("Uživatel") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    heslo, { heslo = it }, label = { Text("Heslo") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    slozka, { slozka = it.trim() }, label = { Text("Výchozí složka (nepovinné)") }, singleLine = true,
                    placeholder = { Text("/srv/…") }, modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "Heslo se ukládá zašifrované v bezpečném čipu telefonu.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (puvodni != null) {
                    Spacer(Modifier.height(4.dp))
                    TextButton(onClick = {
                        Nas.zapomenoutKlice(ctx)
                        zprava(ctx, "Klíč serveru zapomenut – při dalším připojení se uloží nový")
                    }) { Text("Zapomenout klíč serveru") }
                    TextButton(onClick = { smazat = true }) { Text("Smazat připojení", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            Button(enabled = platne, onClick = {
                ulozit(
                    Pripojeni(
                        puvodni?.id ?: UUID.randomUUID().toString(), nazev.ifBlank { host }, host,
                        port.toInt(), uzivatel, heslo, slozka
                    )
                )
            }) { Text("Uložit") }
        },
        dismissButton = { TextButton(onClick = zavrit) { Text("Zrušit") } }
    )
    if (smazat && puvodni != null) Potvrzeni(
        "Smazat připojení?", puvodni.nazev, "Smazat",
        ok = { PripojeniUloziste.odebrat(ctx, puvodni.id); smazat = false; zavrit() },
        zrusit = { smazat = false }
    )
}

private data class NasVysledek(val dir: String, val seznam: List<VzdSoubor>?, val chyba: String?)

private val pametNas = PametSeznamu<NasVysledek>(60)

val pametNahledu = object : android.util.LruCache<String, android.graphics.Bitmap>(24 shl 20) {
    override fun sizeOf(k: String, b: android.graphics.Bitmap) = b.byteCount
}
private val vyrobaNahledu = kotlinx.coroutines.sync.Semaphore(2)
private fun klicNahledu(p: Pripojeni, s: VzdSoubor) = "${p.id}|${s.cesta}|${s.zmeneno}"
fun nahledZPameti(p: Pripojeni, s: VzdSoubor) = pametNahledu.get(klicNahledu(p, s))

/** Přes mobilní data se náhledy ani sousední fotky dopředu nestahují. */
fun placenaSit(ctx: android.content.Context) = ctx.getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered

@Composable
fun NahledNas(p: Pripojeni, s: VzdSoubor) {
    val druh = if (s.slozka) Druh.SLOZKA else druhJmena(s.jmeno)
    if (druh != Druh.OBRAZEK) { IkonaDruhu(druh, Modifier.fillMaxSize()); return }
    val ctx = LocalContext.current
    val k = klicNahledu(p, s)
    val b by produceState(pametNahledu.get(k), k) {
        if (value == null && !placenaSit(ctx)) {
            // Co při rychlém posouvání odjede z obrazovky, se ve frontě zruší.
            vyrobaNahledu.acquire()
            try {
                value = withContext(Dispatchers.IO) { runCatching { Nas.nahled(ctx, p, s) }.getOrNull() }?.also { pametNahledu.put(k, it) }
            } finally {
                vyrobaNahledu.release()
            }
        }
    }
    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp))) {
        IkonaDruhu(druh, Modifier.fillMaxSize())
        b?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

/** Fotky a videa jdou listovat, ostatní se stáhne a otevře v příslušné aplikaci. */
suspend fun otevriNas(ctx: android.content.Context, p: Pripojeni, s: VzdSoubor, vedle: List<VzdSoubor>) {
    if (jeMedium(s.jmeno)) {
        val m = vedle.filter { !it.slozka && jeMedium(it.jmeno) }.ifEmpty { listOf(s) }
        Nav.jdi(Obr.NasFotky(p, m, m.indexOf(s).coerceAtLeast(0)))
    } else sPrubehem(ctx, "Stahuji ${s.jmeno}…") { Nas.stahnoutDocasne(ctx, p, s.cesta) }?.let { otevrit(ctx, it) }
}

fun stahniZNas(ctx: android.content.Context, p: Pripojeni, sez: List<VzdSoubor>) {
    val co = if (sez.size == 1) sez[0].jmeno else polozek(sez.size)
    AppScope.launch {
        val cil = File(Uloziste.stazene(), "NAS")
        val nove = Prenosy.proved(ctx, "Stahuji $co") {
            cil.mkdirs()
            Nas.stahnout(ctx, p, sez.map { it.cesta to it.slozka }, cil).also { Soubory.ohlasit(ctx, it) }
        }
        Zmeny.nahlas()
        if (nove != null) Prenosy.oznam(ctx, "Staženo: $co je ve Stažené › NAS", "Otevřít") { Nav.jdi(Obr.Slozka(Uloziste.stazene(), "Stažené", cil)) }
    }
}

/**
 * Akce s vybranými položkami na NAS, stejné v seznamu i ve výsledcích hledání.
 * Musí být v obrazovce pořád: dialogy patří i k výběru, který už se zrušil.
 */
@Composable
fun AkceNas(
    p: Pripojeni, vybrane: androidx.compose.runtime.snapshots.SnapshotStateList<VzdSoubor>, nabidka: MutableState<Boolean>, druhy: Cil? = null,
    ukazat: ((VzdSoubor) -> Unit)? = null, obnov: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var natrvalo by remember { mutableStateOf<List<VzdSoubor>>(emptyList()) }
    var prejmenovat by remember { mutableStateOf<VzdSoubor?>(null) }
    val zmeneno = { Zmeny.nahlasNas(); obnov() }
    val vlozit = if (druhy != null) rememberVlozit(druhy, zahodit = true, zacatek = { vybrane.clear() }) else null

    fun smazat() {
        val sez = vybrane.toList()
        vybrane.clear()
        AppScope.launch {
            val v = sPrubehem(ctx, "Přesouvám do koše na NAS…") { Nas.doKose(ctx, p, sez.map { it.cesta }) }
            zmeneno()
            if (v == null) return@launch
            val (vKosi, neslo) = v
            if (vKosi.isNotEmpty()) Oznameni.ukaz(if (vKosi.size == 1) "„${vKosi[0].jmeno}“ je v koši na NAS" else "Do koše na NAS: ${polozek(vKosi.size)}", "Vrátit") {
                AppScope.launch { sPrubehem(ctx, "Vracím…") { Nas.obnovitZKose(ctx, p, vKosi) }; zmeneno() }
            }
            if (neslo.isNotEmpty()) natrvalo = sez.filter { it.cesta in neslo }
        }
    }
    fun doSchranky(presun: Boolean) {
        Schranka.nastav(vybrane.map { Polozka.Vzd(p.id, it.cesta, it.slozka) }, presun)
        if (vlozit != null) vlozit() else vybrane.clear()
    }
    val jeden = vybrane.singleOrNull()
    val hlavni = listOf(
        Akce(Icons.Filled.Download, "Stáhnout") { stahniZNas(ctx, p, vybrane.toList()); vybrane.clear() },
        Akce(Icons.Filled.ContentCopy, "Kopírovat") { doSchranky(false) },
        Akce(Icons.Filled.ContentCut, "Přesunout") { doSchranky(true) },
        Akce(Icons.Filled.Delete, "Smazat") { smazat() },
    )
    val dalsi = buildList {
        if (ukazat != null && jeden != null) add(Akce(Icons.Filled.FolderOpen, "Ukázat ve složce") { vybrane.clear(); ukazat(jeden) })
        add(Akce(Icons.Filled.Download, "Stáhnout do vybrané složky") {
            Schranka.nastav(vybrane.map { Polozka.Vzd(p.id, it.cesta, it.slozka) }, false); vybrane.clear(); Nav.vyberMista()
        })
        if (jeden != null) add(Akce(Icons.Filled.DriveFileRenameOutline, "Přejmenovat") { prejmenovat = jeden })
        if (jeden != null && jeden.slozka) {
            val c = Cesta.nas(p.id, jeden.cesta)
            add(Akce(Icons.Filled.Star, if (c in Nastaveni.oblibene) "Odebrat z oblíbených" else "Přidat do oblíbených") { Nastaveni.prepniOblibene(c); vybrane.clear() })
            add(Akce(Icons.Filled.EnhancedEncryption, "Zamknout složku") { val m = Misto.Vzd(p, jeden.cesta); vybrane.clear(); Nav.jdi(Obr.Zamek(m)) })
        }
    }
    if (vybrane.isNotEmpty()) SpodniAkce(hlavni) { zavri ->
        dalsi.forEach { x -> DropdownMenuItem(text = { Text(x.popis) }, leadingIcon = { Icon(x.ikona, null) }, onClick = { zavri(); x.klik() }) }
    }
    if (nabidka.value) { if (jeden != null) NabidkaDialog(jeden.jmeno, hlavni + dalsi) { nabidka.value = false } else nabidka.value = false }
    prejmenovat?.let { s ->
        TextDialog("Přejmenovat", s.jmeno, ok = { jmeno ->
            prejmenovat = null; vybrane.clear()
            scope.launch { sPrubehem(ctx, "Přejmenovávám…") { Nas.prejmenovat(ctx, p, s.cesta, jmeno) }; zmeneno() }
        }, zrusit = { prejmenovat = null })
    }
    if (natrvalo.isNotEmpty()) Potvrzeni(
        "Do koše to nejde. Smazat natrvalo?",
        "Na tomhle místě NAS nedovolí založit koš. Nenávratně se smaže: " + natrvalo.take(5).joinToString(", ") { it.jmeno } + (if (natrvalo.size > 5) " a další, celkem ${natrvalo.size}" else ""),
        "Smazat natrvalo",
        ok = {
            val sez = natrvalo
            natrvalo = emptyList()
            scope.launch { sPrubehem(ctx, "Mažu na NAS…") { Nas.smazat(ctx, p, sez.map { it.cesta to it.slozka }) }; zmeneno() }
        },
        zrusit = { natrvalo = emptyList() }
    )
}

@Composable
fun NasObr(o: Obr.Nas, druhy: Cil? = null, aktivni: Boolean = true, umisteni: (@Composable () -> Unit)? = null) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var obnova by remember { mutableIntStateOf(0) }
    var chybaDomov by remember { mutableStateOf<String?>(null) }
    var neznamy by remember { mutableStateOf<NeznamyServer?>(null) }
    neznamy?.let { n ->
        AlertDialog(
            onDismissRequest = { neznamy = null },
            title = { Text("První připojení") },
            text = {
                Text(
                    "NAS ${n.adresa} se hlásí tímhle otiskem:\n\n${n.otisk}\n\nPokud jsi doma na své Wi-Fi, potvrď ho. Příště aplikace NAS s jiným otiskem odmítne. " +
                        "Otisk si můžeš ověřit přímo na NAS příkazem: ssh-keyscan localhost | ssh-keygen -lf -"
                )
            },
            confirmButton = { Button(onClick = { Nas.potvrdit(o.p.id, n.otisk); neznamy = null; obnova++ }) { Text("Je to můj NAS") } },
            dismissButton = { TextButton(onClick = { neznamy = null; Nav.zpet() }) { Text("Zrušit") } }
        )
    }
    val skryte = Nastaveni.skryte
    ZapisCestu(o.dir?.takeIf { it != "/" && it != o.domov && chybaDomov == null }?.let { Cesta.nas(o.p.id, it) })

    LaunchedEffect(obnova) {
        // Z oblíbených se otevírá rovnou konkrétní složka, výchozí složku je ale potřeba znát taky.
        if (o.domov == null) {
            chybaDomov = null
            val d = withContext(Dispatchers.IO) { runCatching { Nas.domov(ctx, o.p) } }
            d.onSuccess { o.domov = it; if (o.dir == null) o.dir = it }.onFailure {
                chybaDomov = chybaText(it)
                if (it is NeznamyServer) neznamy = it
            }
        }
    }
    var nacitam by remember { mutableStateOf(false) }
    val nacteno by produceState<NasVysledek?>(null, o.dir, obnova, Zmeny.nas, skryte, Nastaveni.razeni) {
        val d = o.dir ?: return@produceState
        val klic = "${o.p.id}|$d|$skryte|${Nastaveni.razeni}"
        // Už jednou otevřená složka se ukáže hned a mezitím se obnoví.
        value = pametNas[klic]
        nacitam = true
        try {
            val v = withContext(Dispatchers.IO) {
                runCatching { Nas.seznam(ctx, o.p, d) }.fold({ NasVysledek(d, it, null) }, { NasVysledek(d, null, chybaText(it)) })
            }
            value = v
            // Zamčená složka se pozná z obsahu, starý obsah by po odemčení mátl.
            if (v.seznam != null && v.seznam.none { it.jmeno == Zamek.SLOZKA }) pametNas[klic] = v else pametNas.zapomen(klic)
        } finally {
            nacitam = false
        }
    }
    // Obsah předchozí složky se nesmí ani na okamžik tvářit jako obsah téhle.
    val vysledek = nacteno?.takeIf { it.dir == o.dir }
    val vybrane = o.vybrane
    fun jdi(d: String) {
        val z = o.dir
        if (z != null) { o.posledni[z] = o.stav.firstVisibleItemIndex; o.historie.odchod(z, d) }
        vybrane.clear(); o.dir = d
    }
    LaunchedEffect(o.dir, vysledek?.seznam != null) {
        val d = o.dir
        if (d != null && vysledek?.seznam != null && o.posledniDir != d) {
            if (o.posledniDir != null) o.stav.scrollToItem(o.posledni.remove(d) ?: 0)
            o.posledniDir = d
        }
    }
    // Zamčenou složku poznáme až po otevření; místo jejího obsahu se ukáže odemykání.
    LaunchedEffect(vysledek) {
        val d = o.dir ?: return@LaunchedEffect
        if (vysledek?.seznam?.any { it.slozka && it.cesta == Nas.spoj(d, Zamek.SLOZKA) } != true) return@LaunchedEffect
        val z = o.historie.zpet()
        // V panelu se nesmí zavřít celé dva panely, jen vyjít ze zamčené složky.
        if (z != null) o.dir = z else if (umisteni != null) o.dir = Nas.rodic(d) else Nav.zpet()
        Nav.jdi(Obr.Zamek(Misto.Vzd(o.p, d)))
    }
    // Po obnovení zůstane vybrané jen to, co ve složce pořád je.
    LaunchedEffect(nacteno) {
        val l = nacteno?.takeIf { it.dir == o.dir }?.seznam ?: return@LaunchedEffect
        if (vybrane.isNotEmpty()) { val c = vybrane.mapTo(HashSet()) { it.cesta }; vybrane.clear(); vybrane.addAll(l.filter { it.cesta in c }) }
    }
    var dialog by remember { mutableStateOf<String?>(null) }
    val nabidka = remember { mutableStateOf(false) }
    val misto by produceState<Pair<Long, Long>?>(null, o.dir) {
        val d = o.dir
        if (d != null) value = withContext(Dispatchers.IO) { runCatching { Nas.misto(ctx, o.p, d) }.getOrNull() }
    }
    fun prepni(v: VzdSoubor) { if (v in vybrane) vybrane.remove(v) else vybrane.add(v) }
    val nazevSlozky = o.dir?.let { if (it == "/") o.p.nazev else Nas.nazev(it.trimEnd('/').substringAfterLast('/')) } ?: o.p.nazev

    BackHandler(aktivni && (vybrane.isNotEmpty() || !o.historie.prazdna)) {
        if (vybrane.isNotEmpty()) vybrane.clear() else o.historie.zpet()?.let { o.dir = it }
    }

    val vlozit = rememberVlozit(Cil.Vzd(o.p, o.dir ?: "/"))

    Scaffold(
        topBar = {
            Column {
                val l = vysledek?.seznam
                if (vybrane.isEmpty()) Lista(
                    nazevSlozky,
                    if (o.dir == null) "Připojuji…" else listOfNotNull("NAS", l?.let { polozek(it.size) }, misto?.let { "volných ${velikost(it.first)}" }).joinToString(" • ")
                ) {
                    umisteni?.invoke()
                    if (umisteni == null) IconButton(enabled = o.dir != null, onClick = { o.dir?.let { Nav.jdi(Obr.HledaniNas(o.p, it, nazevSlozky)) } }) { Icon(Icons.Filled.Search, "Hledat na NAS v této složce") }
                    MistaNas(o) { jdi(it) }
                    NabidkaNas(o, umisteni != null, { obnova++ }) { dialog = "nova" }
                } else VyberLista(
                    vybrane.size, { vybrane.clear() }, { vybrane.clear(); l?.let { vybrane.addAll(it) } },
                    { val z = l.orEmpty().filter { it !in vybrane }; vybrane.clear(); vybrane.addAll(z) },
                    popisVyberu(vybrane.count { it.slozka }, vybrane.sumOf { if (it.slozka) 0 else it.velikost })
                )
                // Vždy celá cesta od kořene: z výchozí složky se musí jít dostat i na jiné disky.
                val d = o.dir
                if (vybrane.isEmpty() && d != null) {
                    val casti = d.split('/').filter { it.isNotEmpty() }
                    Drobky(listOf(o.p.nazev to { jdi("/") }) + casti.indices.map { i -> Nas.nazev(casti[i]) to { jdi("/" + casti.take(i + 1).joinToString("/")) } }, domu = umisteni == null) { if (d != "/") Hvezdicka(Cesta.nas(o.p.id, d)) }
                }
                if (nacitam && vysledek != null) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            }
        },
        bottomBar = {
            Column {
                AkceNas(o.p, vybrane, nabidka, druhy) { obnova++ }
                if (vybrane.isEmpty()) SchrankaLista(if (o.dir == "/") o.p.nazev else "$nazevSlozky (NAS)", vysledek?.seznam != null && chybaDomov == null, { dialog = "nova" }, vlozit)
            }
        }
    ) { pad ->
        val v = vysledek
        when {
            chybaDomov != null -> ChybaNas(pad, chybaDomov!!, o.p) { obnova++ }
            v == null -> Nacitani(pad)
            v.chyba != null -> ChybaNas(pad, v.chyba, o.p) { obnova++ }
            v.seznam.isNullOrEmpty() -> Prazdne(pad, "Prázdná složka")
            else -> {
                val l = v.seznam
                val podleCesty = remember(l) { l.associateBy { it.cesta as Any } }
                LazyColumn(
                    Modifier.padding(pad).fillMaxSize().vyberTahem(o.stav, remember(l) { l.map { it.cesta } }, { podleCesty[it] }, vybrane) { nabidka.value = true },
                    state = o.stav
                ) {
                    items(l, key = { it.cesta }) { s ->
                        val hezky = Nas.nazev(s.jmeno)
                        RadekSouboru(
                            nazev = hezky,
                            popis = if (hezky != s.jmeno) s.jmeno else if (s.slozka) datumText(s.zmeneno) else "${velikost(s.velikost)} • ${datumText(s.zmeneno)}",
                            vybrano = s in vybrane,
                            klik = {
                                when {
                                    vybrane.isNotEmpty() -> prepni(s)
                                    s.slozka -> jdi(s.cesta)
                                    else -> scope.launch { otevriNas(ctx, o.p, s, l) }
                                }
                            },
                            dlouze = { prepni(s) }, rezim = vybrane.isNotEmpty(), tahem = true
                        ) { NahledNas(o.p, s) }
                    }
                }
            }
        }
    }

    when (dialog) {
        "nova" -> TextDialog("Nová složka na NAS", "", ok = { jmeno ->
            dialog = null
            val d = o.dir ?: return@TextDialog
            scope.launch {
                val ok = sPrubehem(ctx, "Vytvářím složku…") { Nas.novaSlozka(ctx, o.p, d, jmeno); true }
                // Při ukládání se nová složka zakládá proto, aby se do ní něco dalo.
                if (ok == true && Schranka.polozky.isNotEmpty()) jdi(Nas.spoj(d, jmeno)) else obnova++
            }
        }, zrusit = { dialog = null })

    }
}

/** Rychlý skok na disky a sdílené složky. */
@Composable
private fun MistaNas(o: Obr.Nas, jdi: (String) -> Unit) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.Storage, "Disky na NAS") }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            val mista by produceState<List<Pair<String, String>>?>(null) { value = withContext(Dispatchers.IO) { runCatching { Nas.mista(ctx, o.p) }.getOrDefault(emptyList()) } }
            o.domov?.let { d -> DropdownMenuItem(text = { Text("Výchozí složka") }, leadingIcon = { Icon(Icons.Filled.Home, null) }, onClick = { menu = false; jdi(d) }) }
            val m = mista
            if (m == null) DropdownMenuItem(text = { Text("Hledám disky…") }, onClick = {}, enabled = false)
            m?.forEach { (n, c) ->
                DropdownMenuItem(text = {
                    Column { Text(n); Text(c, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }, leadingIcon = { Icon(Icons.Filled.Storage, null) }, onClick = { menu = false; jdi(c) })
            }
            DropdownMenuItem(text = { Text("Celý NAS (/)") }, leadingIcon = { Icon(Icons.Filled.Dns, null) }, onClick = { menu = false; jdi("/") })
        }
    }
}

@Composable
private fun NabidkaNas(o: Obr.Nas, vPanelu: Boolean, obnovit: () -> Unit, novaSlozka: () -> Unit) {
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Další") }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Nová složka") }, leadingIcon = { Icon(Icons.Filled.CreateNewFolder, null) }, onClick = { menu = false; novaSlozka() })
            DropdownMenuItem(text = { Text("Obnovit") }, leadingIcon = { Icon(Icons.Filled.Refresh, null) }, onClick = { menu = false; obnovit() })
            if (!vPanelu) DropdownMenuItem(text = { Text("Dva panely") }, leadingIcon = { Icon(Icons.Filled.VerticalSplit, null) }, onClick = {
                menu = false
                Nav.jdi(Obr.DvaPanely(Obr.Slozka(android.os.Environment.getExternalStorageDirectory(), "Hlavní úložiště"), Obr.Nas(o.p).also { it.dir = o.dir }).also { it.aktivni = 1 })
            })
            DropdownMenuItem(text = { Text("Koš na NAS") }, leadingIcon = { Icon(Icons.Filled.Delete, null) }, onClick = { menu = false; Nav.jdi(Obr.KosNas(o.p)) })
            val d = o.dir
            if (d != null && d != o.domov) DropdownMenuItem(text = { Text("Otevírat NAS v téhle složce") }, leadingIcon = { Icon(Icons.Filled.Home, null) }, onClick = {
                menu = false
                // Čerstvé údaje, ne ty z doby otevření obrazovky.
                PripojeniUloziste.najdi(o.p.id)?.let { PripojeniUloziste.ulozit(ctx, it.copy(slozka = d)); o.domov = d; Oznameni.ukaz("NAS se příště otevře tady") }
            })
            HorizontalDivider()
            PolozkyRazeni { menu = false }
        }
    }
}

@Composable
fun KosNasObr(o: Obr.KosNas) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var obnova by remember { mutableIntStateOf(0) }
    val data by produceState<Result<List<Nas.VKosi>>?>(null, obnova) { value = withContext(Dispatchers.IO) { runCatching { Nas.obsahKose(ctx, o.p) } } }
    var smazat by remember { mutableStateOf<List<Nas.VKosi>>(emptyList()) }
    Scaffold(topBar = {
        Lista("Koš na NAS", data?.getOrNull()?.let { "${o.p.nazev} • ${polozek(it.size)}" } ?: o.p.nazev) {
            if (!data?.getOrNull().isNullOrEmpty()) IconButton(onClick = { smazat = data?.getOrNull().orEmpty() }) { Icon(Icons.Filled.DeleteSweep, "Vysypat koš na NAS") }
        }
    }) { pad ->
        val r = data
        val l = r?.getOrNull()
        when {
            r == null -> Nacitani(pad)
            l == null -> ChybaNas(pad, chybaText(r.exceptionOrNull()!!), o.p) { obnova++ }
            l.isEmpty() -> Prazdne(pad, "Koš na NAS je prázdný")
            else -> LazyColumn(Modifier.padding(pad).fillMaxSize()) {
                items(l, key = { it.dir }) { v ->
                    var menu by remember { mutableStateOf(false) }
                    Box {
                        RadekSouboru(v.jmeno, "Smazáno ${datumText(v.kdy)}\n${v.puvodni}", false, { menu = true }, { menu = true }) {
                            IkonaDruhu(if (v.slozka) Druh.SLOZKA else druhJmena(v.jmeno), Modifier.fillMaxSize())
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Vrátit na původní místo") }, onClick = {
                                menu = false
                                scope.launch { if (sPrubehem(ctx, "Vracím…") { Nas.obnovitZKose(ctx, o.p, listOf(v)); true } == true) Oznameni.ukaz("„${v.jmeno}“ je zpátky"); obnova++ }
                            })
                            DropdownMenuItem(text = { Text("Smazat natrvalo") }, onClick = { menu = false; smazat = listOf(v) })
                        }
                    }
                }
            }
        }
    }
    if (smazat.isNotEmpty()) Potvrzeni(
        "Smazat natrvalo?", if (smazat.size == 1) "„${smazat[0].jmeno}“ už nepůjde vrátit." else "${polozek(smazat.size)} z koše na NAS už nepůjde vrátit.", "Smazat",
        ok = { val s = smazat; smazat = emptyList(); scope.launch { sPrubehem(ctx, "Mažu na NAS…") { Nas.smazatZKose(ctx, o.p, s) }; obnova++ } }, zrusit = { smazat = emptyList() }
    )
}

@Composable
private fun ChybaNas(pad: PaddingValues, text: String, p: Pripojeni, znovu: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var kroky by remember { mutableStateOf<List<Pair<Boolean, String>>?>(null) }
    var zjistuji by remember { mutableStateOf(false) }
    Column(
        Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(16.dp))
        Button(onClick = { kroky = null; znovu() }, modifier = Modifier.fillMaxWidth()) { Text("Zkusit znovu") }
        FilledTonalButton(enabled = !zjistuji, modifier = Modifier.fillMaxWidth(), onClick = {
            zjistuji = true
            scope.launch {
                kroky = withContext(Dispatchers.IO) { Nas.zjistiPricinu(ctx, p) }
                zjistuji = false
            }
        }) { Text(if (zjistuji) "Zkouším krok za krokem…" else "Zjistit příčinu") }
        kroky?.let { l ->
            Spacer(Modifier.height(16.dp))
            l.forEach { (ok, t) ->
                Text((if (ok) "✓ " else "✗ ") + t, Modifier.padding(vertical = 4.dp), color = if (ok) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error)
            }
            TextButton(onClick = { kopirovatText(ctx, l.joinToString("\n") { (ok, t) -> (if (ok) "OK: " else "CHYBA: ") + t }) }) { Text("Zkopírovat výsledek") }
        }
    }
}
