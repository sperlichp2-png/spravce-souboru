package cz.sperlich.soubory.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import cz.sperlich.soubory.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val NEJVIC = 1000
private const val NEJVIC_PROJIT = 300_000

/** NAS se projde jednou a při dalším psaní se už jen filtruje, takže hledání odpovídá hned. */
@Composable
fun HledaniNasObr(o: Obr.HledaniNas) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val fm = LocalFocusManager.current
    val vybrane = o.vybrane
    val nabidka = remember { mutableStateOf(false) }
    var chyba by remember { mutableStateOf<String?>(null) }
    var znovu by remember { mutableIntStateOf(0) }
    val zadano = o.text.isNotBlank() || o.filtr != FiltrHledani.VSE || o.velke || o.nove
    val skryte = Nastaveni.skryte

    LaunchedEffect(zadano, znovu, skryte) {
        if (!zadano || o.cele) return@LaunchedEffect
        chyba = null
        o.vse.clear(); o.pocet = 0
        val ja = this
        val kanal = kotlinx.coroutines.channels.Channel<List<Pair<String, VzdSoubor>>>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        launch { for (d in kanal) { o.vse += d; o.pocet = o.vse.size } }
        val r = withContext(Dispatchers.IO) {
            runCatching { Nas.projdi(ctx, o.p, o.koren, skryte, { ja.isActive && o.pocet < NEJVIC_PROJIT }) { d -> kanal.trySend(d.map { prosty(it.jmeno) to it }) } }
        }
        kanal.close()
        r.onSuccess { o.cele = true }.onFailure { chyba = chybaText(it) }
    }
    val nalezy by produceState<List<VzdSoubor>?>(null, o.text, o.filtr, o.velke, o.nove, o.pocet, o.cele) {
        if (!zadano) { value = null; return@produceState }
        delay(120)
        val vse = ArrayList(o.vse)
        val slova = prosty(o.text).split(' ').filter { it.isNotBlank() }
        val od = System.currentTimeMillis() - 7 * 86_400_000L
        value = withContext(Dispatchers.Default) {
            vse.asSequence().filter { (j, v) ->
                slova.all { it in j } && (o.filtr.druh == null || o.filtr.druh == (if (v.slozka) Druh.SLOZKA else druhJmena(v.jmeno))) &&
                    (!o.velke || (!v.slozka && v.velikost >= 100L shl 20)) && (!o.nove || (!v.slozka && v.zmeneno >= od))
            }.map { it.second }.take(NEJVIC).toList()
        }
    }
    LaunchedEffect(Unit) { if (o.text.isEmpty()) runCatching { focus.requestFocus() } }
    BackHandler(vybrane.isNotEmpty()) { vybrane.clear() }
    fun prepni(v: VzdSoubor) { if (v in vybrane) vybrane.remove(v) else vybrane.add(v) }

    Scaffold(
        topBar = {
            Column {
                val n = nalezy.orEmpty()
                if (vybrane.isEmpty()) Lista(titulekObsah = {
                    BasicTextField(
                        o.text, { o.text = it }, singleLine = true,
                        textStyle = MaterialTheme.typography.titleMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions { fm.clearFocus() },
                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        decorationBox = { pole ->
                            if (o.text.isEmpty()) Text("Hledat na NAS: ${o.nazev}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                            pole()
                        }
                    )
                }) { if (o.text.isNotEmpty()) IconButton(onClick = { o.text = "" }) { Icon(Icons.Filled.Close, "Smazat text") } }
                else VyberLista(vybrane.size, { vybrane.clear() }, { vybrane.clear(); vybrane.addAll(n) }, { val z = n.filter { it !in vybrane }; vybrane.clear(); vybrane.addAll(z) },
                    popisVyberu(vybrane.count { it.slozka }, vybrane.sumOf { if (it.slozka) 0 else it.velikost }))
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FiltrHledani.entries.forEach { f -> FilterChip(o.filtr == f, { o.filtr = f }, label = { Text(f.popis) }) }
                    FilterChip(o.velke, { o.velke = !o.velke }, label = { Text("Nad 100 MB") })
                    FilterChip(o.nove, { o.nove = !o.nove }, label = { Text("Posledních 7 dní") })
                }
                if (zadano && !o.cele && chyba == null) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp)) else Spacer(Modifier.height(2.dp))
            }
        },
        bottomBar = {
            // Po změně na NAS už průchod neodpovídá skutečnosti.
            AkceNas(o.p, vybrane, nabidka, ukazat = { Nav.jdi(Obr.Nas(o.p).also { n -> n.dir = Nas.rodic(it.cesta) }) }) { o.cele = false; znovu++ }
        }
    ) { pad ->
        val n = nalezy
        when {
            chyba != null -> Column(Modifier.padding(pad).fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center) {
                Text(chyba!!)
                Button(onClick = { znovu++ }) { Text("Zkusit znovu") }
            }
            !zadano || n == null -> Prazdne(pad, "Piš část názvu. Na háčcích, čárkách ani velikosti písmen nezáleží.")
            n.isEmpty() -> if (o.cele) Prazdne(pad, "Nic jsem nenašel") else Prazdne(pad, "Prohledávám NAS…")
            else -> LazyColumn(
                Modifier.padding(pad).fillMaxSize().vyberTahem(o.stav, remember(n) { n.map { it.cesta } }, { k -> n.firstOrNull { it.cesta == k } }, vybrane) { nabidka.value = true },
                state = o.stav, contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                item {
                    Text(
                        (if (n.size >= NEJVIC) "Prvních $NEJVIC nálezů, upřesni hledání" else "Nalezeno: ${n.size}") + if (o.cele) "" else " • prohledáno ${o.pocet}…",
                        style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp, 8.dp)
                    )
                }
                items(n, key = { it.cesta }) { s ->
                    val kde = Nas.rodic(s.cesta).removePrefix(o.koren).trim('/').ifEmpty { o.nazev }
                    RadekSouboru(
                        s.jmeno, if (s.slozka) kde else "${velikost(s.velikost)} • $kde", s in vybrane,
                        klik = {
                            when {
                                vybrane.isNotEmpty() -> prepni(s)
                                s.slozka -> Nav.jdi(Obr.Nas(o.p).also { it.dir = s.cesta })
                                else -> scope.launch { otevriNas(ctx, o.p, s, n) }
                            }
                        },
                        dlouze = { prepni(s) }, rezim = vybrane.isNotEmpty(), tahem = true
                    ) { NahledNas(o.p, s) }
                }
            }
        }
    }
}
