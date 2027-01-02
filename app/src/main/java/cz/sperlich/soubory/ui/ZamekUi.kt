package cz.sperlich.soubory.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cz.sperlich.soubory.Druh
import cz.sperlich.soubory.Nav
import cz.sperlich.soubory.Obr
import cz.sperlich.soubory.Prubeh
import cz.sperlich.soubory.Sklad
import cz.sperlich.soubory.StavZamku
import cz.sperlich.soubory.Vysledek
import cz.sperlich.soubory.Soubory
import cz.sperlich.soubory.Trezor
import cz.sperlich.soubory.Uloziste
import cz.sperlich.soubory.VZamku
import cz.sperlich.soubory.Zamek
import cz.sperlich.soubory.Zamky
import cz.sperlich.soubory.chybaText
import cz.sperlich.soubory.datumText
import cz.sperlich.soubory.druhJmena
import cz.sperlich.soubory.otevrit
import cz.sperlich.soubory.sPrubehem
import cz.sperlich.soubory.velikost
import cz.sperlich.soubory.zprava
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun IkonaZamku(modifier: Modifier = Modifier, velka: Boolean = false) {
    val b = MaterialTheme.colorScheme.primary
    Box(
        modifier.clip(RoundedCornerShape(10.dp)).background(b.copy(alpha = 0.15f)),
        contentAlignment = Alignment.Center
    ) { Icon(Icons.Filled.Lock, null, tint = b, modifier = Modifier.size(if (velka) 44.dp else 26.dp)) }
}

/** Co se o složce zjistilo před odemčením. */
private sealed class StavSlozky {
    data object Zjistuji : StavSlozky()
    data class Chyba(val text: String) : StavSlozky()
    data class Volna(val sklad: Sklad) : StavSlozky()
    data class Zamcena(val sklad: Sklad, val id: String) : StavSlozky()
}

@Composable
fun ZamekObr(o: Obr.Zamek) {
    val ctx = LocalContext.current
    // Rozsah drží celá obrazovka, takže běžící operaci nepřeruší samotné zamčení.
    val scope = rememberCoroutineScope()
    var pokus by remember { mutableIntStateOf(0) }
    var stav by remember { mutableStateOf<StavSlozky>(StavSlozky.Zjistuji) }
    var zachranny by remember { mutableStateOf<Pair<Zamek, String>?>(null) }
    var chyby by remember { mutableStateOf<Vysledek?>(null) }
    val z = Zamky.otevreny?.takeIf { Zamky.misto == o.misto }

    fun zavriNepouzity() {
        val s = when (val x = stav) {
            is StavSlozky.Volna -> x.sklad
            is StavSlozky.Zamcena -> x.sklad
            else -> null
        }
        if (s != null && s !== Zamky.otevreny?.sklad && !Prubeh.aktivni) Zamky.zavri(s)
    }

    DisposableEffect(Unit) {
        onDispose { zavriNepouzity(); if (o !in Nav.zasobnik) { Zamky.zamknout(); Zamky.uklidit(ctx) } }
    }

    LaunchedEffect(z == null, pokus) {
        if (z != null) return@LaunchedEffect
        o.vybrane.clear()
        zavriNepouzity()
        stav = StavSlozky.Zjistuji
        stav = withContext(Dispatchers.IO) {
            val s = o.misto.sklad(ctx)
            runCatching {
                if (Zamek.jeZamcena(s)) StavSlozky.Zamcena(s, Zamek.nactiKlic(s, Zamky.kopieKlice(ctx, o.misto)).getString("id")) else StavSlozky.Volna(s)
            }.getOrElse { Zamky.zavri(s); StavSlozky.Chyba(chybaText(it)) }
        }
    }

    fun zasifruj(zam: Zamek) {
        scope.launch {
            val v = sPrubehem(ctx, "Šifruji a kontroluji…") { zam.zasifrujVolne { h, c -> Prubeh.krok(h, c) } }
            if (Zamky.otevreny !== zam) Zamky.zavri(zam.sklad)
            when {
                v == null -> zprava(ctx, "Nedokončeno, originály zůstaly. Odemkni složku a dej „Zašifrovat“, bude se pokračovat.")
                v.chyby.isEmpty() -> zprava(ctx, "Zašifrováno. Originály zatím zůstaly na místě.")
                else -> chyby = v
            }
            pokus++
        }
    }

    chyby?.let { ChybyDialog(it) { chyby = null } }

    val zz = zachranny
    if (zz != null) {
        ZachrannyKod(zz.second) {
            zachranny = null
            zasifruj(zz.first)
        }
        return
    }
    if (z != null) {
        ObsahZamku(o, z, scope, pokus, ::zasifruj)
        return
    }
    Scaffold(topBar = { Lista(o.misto.nazev, o.misto.popis) }) { pad ->
        when (val s = stav) {
            is StavSlozky.Zjistuji -> Nacitani(pad)
            is StavSlozky.Chyba -> Column(Modifier.padding(pad).padding(32.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(s.text)
                Button(onClick = { pokus++ }) { Text("Zkusit znovu") }
            }
            is StavSlozky.Volna -> NovyZamek(pad) { kod ->
                scope.launch {
                    val v = sPrubehem(ctx, "Připravuji zámek… (i několik minut)") {
                        Zamek.zaloz(s.sklad, kod, Zamky.stranka(ctx)).also {
                            Zamky.ulozKopiiKlice(ctx, o.misto, it.first)
                            if (o.misto is cz.sperlich.soubory.Misto.Vzd) { cz.sperlich.soubory.Nas.zapomenNahledy(ctx); pametNahledu.evictAll() }
                            (o.misto as? cz.sperlich.soubory.Misto.Lok)?.let { m -> cz.sperlich.soubory.Nahledy.zapomen(m.f) }
                        }
                    }
                    if (v != null) { Zamky.nastav(o.misto, v.first); zachranny = v } else pokus++
                }
            }
            is StavSlozky.Zamcena -> OdemknoutZamek(pad, s.sklad, s.id, Zamky.kopieKlice(ctx, o.misto), scope) {
                Zamky.nastav(o.misto, it)
                val app = ctx.applicationContext
                Thread {
                    Zamky.ulozKopiiKlice(app, o.misto, it)
                    if (runCatching { it.srovnejStranku(Zamky.stranka(app)) }.getOrDefault(false))
                        zprava(app, "Soubor ${Zamek.STRANKA} byl jiný než v aplikaci (starší verze nebo cizí úprava). Obnovil jsem ho.")
                }.start()
            }
        }
    }
}

@Composable
private fun KodPole(hodnota: String, popis: String, zmena: (String) -> Unit) {
    OutlinedTextField(
        value = hodnota, onValueChange = zmena, label = { Text(popis) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun Formular(pad: PaddingValues, obsah: @Composable () -> Unit) {
    Column(
        Modifier.padding(pad).imePadding().fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(Icons.Filled.Lock, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
        obsah()
    }
}

@Composable
private fun NovyZamek(pad: PaddingValues, zamknout: (String) -> Unit) {
    var kod by remember { mutableStateOf("") }
    var kod2 by remember { mutableStateOf("") }
    var navrh by remember { mutableStateOf<String?>(null) }
    val chyba = when {
        kod.isEmpty() -> null
        Zamek.chybaKodu(kod) != null -> Zamek.chybaKodu(kod)
        kod2.isNotEmpty() && kod != kod2 -> "Kódy se neshodují"
        else -> null
    }
    Formular(pad) {
        Text("Zamknout složku", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Zašifruje se obsah i názvy všech souborů a podsložek. Originály zatím zůstanou. Smažeš je sám, až si vyzkoušíš, že zašifrované soubory jdou otevřít.",
            textAlign = TextAlign.Center
        )
        val n = navrh
        if (n == null) OutlinedButton(onClick = {
            val k = Zamek.navrhniKod()
            navrh = k
            kod = k
            kod2 = ""
        }) { Text("Navrhnout silný kód") }
        else SelectionContainer { Text(n, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleLarge) }
        KodPole(kod, "Kód (aspoň 10 znaků)") { kod = it }
        KodPole(kod2, "Kód znovu") { kod2 = it }
        if (chyba != null) Text(chyba, color = MaterialTheme.colorScheme.error)
        Text(
            "Do té doby je potřeba volné místo navíc, stejně velké jako složka. Otisk prstu si zapneš po zamčení, kód pak potřebuješ hlavně na počítači.",
            style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center
        )
        Button(enabled = Zamek.chybaKodu(kod) == null && kod == kod2, onClick = { zamknout(kod) }) { Text("Pokračovat") }
    }
}

@Composable
private fun ZachrannyKod(kod: String, dal: () -> Unit) {
    val ctx = LocalContext.current
    BackHandler {}
    Scaffold(topBar = { Lista("Záchranný kód", zpet = null) }) { pad ->
        Formular(pad) {
            Text("Opiš si záchranný kód", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Otevře složku, když zapomeneš svůj kód. Ukáže se jen teď. Ulož ho mimo telefon i NAS, třeba na papír.",
                textAlign = TextAlign.Center
            )
            SelectionContainer {
                Text(
                    kod.chunked(20).joinToString("\n") { it.trimEnd('-') },
                    fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center
                )
            }
            OutlinedButton(onClick = {
                val clip = ClipData.newPlainText("Záchranný kód", kod)
                clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
                zprava(ctx, "Zkopírováno")
            }) { Text("Kopírovat") }
            Text("Bez kódu i záchranného kódu se k souborům nedostane nikdo.", color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
            Button(onClick = dal) { Text("Mám uloženo, zašifrovat") }
        }
    }
}

@Composable
private fun OdemknoutZamek(pad: PaddingValues, sklad: Sklad, id: String, kopie: String?, scope: CoroutineScope, hotovo: (Zamek) -> Unit) {
    val ctx = LocalContext.current
    var kod by remember { mutableStateOf("") }
    var chyba by remember { mutableStateOf<String?>(null) }
    var pracuji by remember { mutableStateOf(false) }
    var maOtisk by remember { mutableStateOf(Zamky.otiskZapnuty(ctx, id)) }

    fun spust(spatne: String, blok: () -> Zamek?) {
        pracuji = true
        chyba = null
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching(blok) }
            pracuji = false
            r.onSuccess { if (it != null) hotovo(it) else { chyba = spatne; kod = "" } }.onFailure { chyba = chybaText(it) }
        }
    }

    fun zkusOtisk() {
        val c = Zamky.otiskSifraOdemknout(ctx, id)
        if (c == null) {
            maOtisk = Zamky.otiskZapnuty(ctx, id)
            chyba = "Otisk teď nejde použít. Odemkni kódem a otisk zapni znovu."
            return
        }
        otisk(ctx, "Odemknout složku", c) { h -> spust("Odemknutí selhalo") { Zamek.otevri(sklad, id, Zamky.otiskKlic(ctx, id, h), kopie) } }
    }

    LaunchedEffect(Unit) { if (maOtisk) zkusOtisk() }

    Formular(pad) {
        Text("Složka je zamčená", style = MaterialTheme.typography.headlineSmall)
        KodPole(kod, "Kód nebo záchranný kód") { kod = it; chyba = null }
        chyba?.let { Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center) }
        Button(enabled = kod.isNotEmpty() && !pracuji, onClick = { val k = kod; spust("Špatný kód") { Zamek.odemkni(sklad, k, kopie) } }) {
            Text(if (pracuji) "Odemykám…" else "Odemknout")
        }
        if (maOtisk) OutlinedButton(enabled = !pracuji, onClick = { zkusOtisk() }) {
            Icon(Icons.Filled.Fingerprint, null)
            Spacer(Modifier.size(8.dp))
            Text("Otisk prstu")
        }
    }
}

@Composable
private fun ChybyDialog(v: Vysledek, zavrit: () -> Unit) {
    AlertDialog(
        onDismissRequest = zavrit,
        title = { Text("Nepovedlo se: ${v.chyby.size}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("V pořádku: ${v.hotovo}. Tyhle soubory zůstaly, jak byly:")
                v.chyby.take(50).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = zavrit) { Text("Rozumím") } }
    )
}

@Composable
private fun Karta(text: String, tlacitko: String, klik: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(text)
            Spacer(Modifier.height(8.dp))
            Button(onClick = klik) { Text(tlacitko) }
        }
    }
}

private data class RadekZamku(val jmeno: String, val cesta: String, val polozka: VZamku?)

private fun radkyZamku(polozky: List<VZamku>, dir: String): List<RadekZamku> {
    val pre = if (dir.isEmpty()) "" else "$dir/"
    val slozky = sortedSetOf<String>()
    val soubory = ArrayList<RadekZamku>()
    for (p in polozky) {
        if (!p.cesta.startsWith(pre)) continue
        val zb = p.cesta.substring(pre.length)
        when {
            '/' in zb -> slozky += zb.substringBefore('/')
            p.slozka -> slozky += zb
            else -> soubory += RadekZamku(zb, p.cesta, p)
        }
    }
    return slozky.sortedBy { it.lowercase() }.map { RadekZamku(it, pre + it, null) } + soubory.sortedBy { it.jmeno.lowercase() }
}

@Composable
private fun ObsahZamku(o: Obr.Zamek, z: Zamek, scope: CoroutineScope, pokus: Int, zasifruj: (Zamek) -> Unit) {
    val ctx = LocalContext.current
    var obnova by remember { mutableIntStateOf(0) }
    val polozky = remember(z, obnova, pokus) { z.polozky }
    val radky = remember(polozky, o.dir) { radkyZamku(polozky, o.dir) }
    var stav by remember { mutableStateOf(StavZamku(0, 0, 0, false)) }
    var chyby by remember { mutableStateOf<Vysledek?>(null) }
    var novyZachranny by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<String?>(null) }
    var maOtisk by remember { mutableStateOf(Zamky.otiskZapnuty(ctx, z.id)) }
    val vybrane = o.vybrane

    LaunchedEffect(z, pokus, obnova) {
        if (Prubeh.aktivni) return@LaunchedEffect
        withContext(Dispatchers.IO) { runCatching { z.stav() } }.onSuccess { stav = it }
    }
    BackHandler(vybrane.isNotEmpty() || o.dir.isNotEmpty()) {
        if (vybrane.isNotEmpty()) vybrane.clear() else o.dir = o.dir.substringBeforeLast('/', "")
    }

    fun prepni(c: String) { if (c in vybrane) vybrane.remove(c) else vybrane.add(c) }
    fun vybranePolozky(): List<VZamku> {
        val v = vybrane.toList()
        return polozky.filter { p -> v.any { p.cesta == it || p.cesta.startsWith("$it/") } }
    }
    fun <T> operace(text: String, blok: () -> T, po: (T) -> Unit = {}) {
        scope.launch {
            val r = sPrubehem(ctx, text) { blok() }
            if (Zamky.otevreny !== z) Zamky.zavri(z.sklad)
            vybrane.clear()
            obnova++
            if (r != null) po(r)
        }
    }

    val pridat = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        Trezor.nezamykat = false
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val dir = o.dir
        operace("Šifruji…", {
            val zdroje = uris.map { Trezor.zdrojZUri(ctx, it) }
            val celkem = zdroje.sumOf { it.delka.coerceAtLeast(0) } * 2
            var h = 0L
            for (s in zdroje) {
                val jm = s.jmeno.replace('/', '_')
                z.pridej(if (dir.isEmpty()) jm else "$dir/$jm", s.delka, s.otevrit) { h += it; Prubeh.krok(h, celkem) }
            }
            zdroje.size
        }) { zprava(ctx, "Přidáno: $it. Nezašifrované originály v telefonu zůstaly.") }
    }

    Scaffold(
        topBar = {
            if (vybrane.isEmpty()) Lista(o.dir.substringAfterLast('/').ifEmpty { o.misto.nazev }, "Odemčeno • ${o.misto.popis}") {
                IconButton(onClick = { Zamky.zamknout(); Zamky.uklidit(ctx) }) { Icon(Icons.Filled.Lock, "Zamknout") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Další") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(if (maOtisk) "Vypnout otisk prstu" else "Zapnout otisk prstu") },
                            leadingIcon = { Icon(Icons.Filled.Fingerprint, null) },
                            onClick = {
                                menu = false
                                if (maOtisk) { Zamky.otiskVypnout(ctx, z.id); maOtisk = false }
                                else {
                                    val c = runCatching { Zamky.otiskSifraZapnout(z.id) }.getOrNull()
                                    if (c == null) zprava(ctx, "Nejdřív si v nastavení telefonu přidej otisk prstu")
                                    else otisk(ctx, "Zapnout odemykání otiskem", c) { h ->
                                        runCatching { Zamky.otiskUloz(ctx, z, h) }
                                            .onSuccess { maOtisk = true; zprava(ctx, "Otisk prstu zapnut") }
                                            .onFailure { zprava(ctx, "Zapnutí otisku selhalo") }
                                    }
                                }
                            }
                        )
                        DropdownMenuItem(text = { Text("Změnit kód") }, onClick = { menu = false; dialog = "kod" })
                        DropdownMenuItem(text = { Text("Zrušit zámek a vše dešifrovat") }, onClick = { menu = false; dialog = "zrus" })
                    }
                }
            } else VyberLista(vybrane.size, { vybrane.clear() }, { vybrane.clear(); vybrane.addAll(radky.map { it.cesta }) }) {
                IconButton(onClick = {
                    val sez = vybranePolozky()
                    val pre = if (o.dir.isEmpty()) "" else o.dir + "/"
                    operace("Dešifruji do telefonu…", {
                        val koren = File(Uloziste.stazene(), "Ze zámku")
                        val celkem = sez.sumOf { it.velikost }
                        var h = 0L
                        val nove = ArrayList<File>()
                        for (p in sez) {
                            val c = File(koren, Zamky.bezpecneJmeno(p.cesta.removePrefix(pre)))
                            if (p.slozka) { c.mkdirs(); continue }
                            c.parentFile!!.mkdirs()
                            val f = Soubory.volneJmeno(c.parentFile!!, c.name)
                            try {
                                f.outputStream().use { out -> z.desifrujDo(p, out) { h += it; Prubeh.krok(h, celkem) } }
                            } catch (e: Exception) {
                                f.delete()
                                throw e
                            }
                            nove += f
                        }
                        Soubory.ohlasit(ctx, nove)
                    }) { zprava(ctx, "Uloženo do Stažené/Ze zámku") }
                }) { Icon(Icons.Filled.Download, "Uložit do telefonu") }
                IconButton(onClick = { dialog = "smazat" }) { Icon(Icons.Filled.Delete, "Smazat") }
            }
        },
        floatingActionButton = {
            if (vybrane.isEmpty()) FloatingActionButton(onClick = {
                Trezor.nezamykat = true
                pridat.launch(arrayOf("*/*"))
            }) { Icon(Icons.Filled.Add, "Přidat soubory") }
        }
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (stav.cizi) Karta(
                "Se složkou právě pracuje jiné zařízení, nebo na něm práce skončila uprostřed. Do té doby nejdou dělat změny.", "Převzít…"
            ) { dialog = "prevzit" }
            if (z.klicVadny) Karta(
                "Klíč na úložišti je poškozený nebo podvržený, tvůj kód nemusí fungovat. Dokud je složka otevřená, nastav nový.", "Nastavit nový kód"
            ) { dialog = "kod" }
            if (stav.nezasifrovane > 0) Karta("Nezašifrovaných souborů ve složce: ${stav.nezasifrovane}", "Zašifrovat") { zasifruj(z) }
            if (stav.originaly > 0) Karta(
                "Zašifrováno, ale originály jsou pořád čitelné: ${stav.originaly}. Zkus si pár zašifrovaných souborů otevřít, pak je smaž.",
                "Smazat originály…"
            ) { dialog = "originaly" }
            if (stav.sirotci > 0) Karta("Zašifrovaných souborů, které chybí v seznamu: ${stav.sirotci}", "Zkontrolovat a vrátit") {
                operace("Kontroluji…", { z.pripojSirotky { h, c -> Prubeh.krok(h, c) } }) { if (it.chyby.isNotEmpty()) chyby = it }
            }
            if (radky.isEmpty()) Prazdne(PaddingValues(), "Prázdná složka")
            else LazyColumn(Modifier.fillMaxSize(), state = o.stav, contentPadding = PaddingValues(bottom = 88.dp)) {
                items(radky, key = { it.cesta + if (it.polozka == null) "/" else "" }) { r ->
                    val p = r.polozka
                    RadekSouboru(
                        nazev = r.jmeno,
                        popis = if (p == null) "Složka" else "${velikost(p.velikost)} • ${datumText(p.zmeneno)}",
                        vybrano = r.cesta in vybrane,
                        klik = {
                            when {
                                vybrane.isNotEmpty() -> prepni(r.cesta)
                                p == null -> o.dir = r.cesta
                                else -> operace("Dešifruji ${r.jmeno}…", { Zamky.docasny(ctx, z, p) }) { f ->
                                    // Mezitím se mohlo zamknout (zhasnutý displej, odchod z aplikace).
                                    if (Zamky.otevreny !== z) Zamky.uklidit(ctx)
                                    else if (druhJmena(f.name) == Druh.OBRAZEK) Nav.jdi(Obr.Prohlizec(listOf(f), 0))
                                    else { Trezor.nezamykat = true; otevrit(ctx, f) }
                                }
                            }
                        },
                        dlouze = { prepni(r.cesta) }
                    ) { IkonaDruhu(if (p == null) Druh.SLOZKA else druhJmena(r.jmeno), Modifier.fillMaxSize()) }
                }
            }
        }
    }

    chyby?.let { ChybyDialog(it) { chyby = null } }

    novyZachranny?.let { k ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Nový záchranný kód") },
            text = { SelectionContainer { Text("Původní už neplatí. Opiš si tenhle:\n\n$k") } },
            confirmButton = { TextButton(onClick = { novyZachranny = null }) { Text("Mám opsáno") } }
        )
    }

    when (dialog) {
        "prevzit" -> Potvrzeni(
            "Převzít složku?", "Udělej to, jen když na druhém telefonu nic neběží. Dvě operace najednou by si mohly smazat soubory.", "Převzít",
            ok = { dialog = null; operace("Přebírám…", { z.prevezmi() }) },
            zrusit = { dialog = null }
        )

        "originaly" -> Potvrzeni(
            "Smazat originály?",
            "Každý originál se před smazáním porovná se zašifrovanou kopií a smaže se, jen když jsou shodné. Pak půjdou soubory otevřít už jen kódem. Máš opsaný záchranný kód?",
            "Mám, smazat",
            ok = {
                dialog = null
                operace("Porovnávám a mažu originály…", { z.smazOriginaly { h, c -> Prubeh.krok(h, c) } }) {
                    if (it.chyby.isNotEmpty()) chyby = it else zprava(ctx, "Smazáno originálů: ${it.hotovo}")
                }
            },
            zrusit = { dialog = null }
        )

        "smazat" -> Potvrzeni(
            "Smazat ze zámku?", "Vybrané položky budou nenávratně smazány.", "Smazat",
            ok = { dialog = null; val s = vybranePolozky(); operace("Mažu…", { z.smaz(s) }) },
            zrusit = { dialog = null }
        )

        "zrus" -> Potvrzeni(
            "Zrušit zámek?", "Všechny soubory se dešifrují zpátky do složky a půjdou otevřít bez kódu.", "Dešifrovat",
            ok = {
                dialog = null
                operace("Dešifruji…", { z.zrus { h, c -> Prubeh.krok(h, c) } }) {
                    if (it.chyby.isNotEmpty()) chyby = it
                    else {
                        Zamky.otiskVypnout(ctx, z.id)
                        Zamky.smazKopiiKlice(ctx, o.misto)
                        Zamky.zamknout()
                        Nav.zasobnik.remove(o)
                        zprava(ctx, "Zámek zrušen, soubory jsou zpátky")
                    }
                }
            },
            zrusit = { dialog = null }
        )

        "kod" -> ZmenaKodu({ dialog = null }) { k ->
            dialog = null
            operace("Měním kód…", { (z.zmenKod(k) ?: "").also { Zamky.ulozKopiiKlice(ctx, o.misto, z) } }) {
                if (it.isEmpty()) zprava(ctx, "Kód změněn. Záchranný kód platí dál.") else novyZachranny = it
            }
        }
    }
}

@Composable
private fun ZmenaKodu(zavrit: () -> Unit, uloz: (String) -> Unit) {
    var kod by remember { mutableStateOf("") }
    var kod2 by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = zavrit,
        title = { Text("Změnit kód") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                KodPole(kod, "Nový kód") { kod = it }
                KodPole(kod2, "Nový kód znovu") { kod2 = it }
                Text(
                    "Kdo znal starý kód a má starší kopii složky, dostane se k ní dál. Pokud kód unikl, zámek zruš a složku zamkni znovu.",
                    style = MaterialTheme.typography.bodySmall
                )
                if (kod.isNotEmpty()) Zamek.chybaKodu(kod)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = Zamek.chybaKodu(kod) == null && kod == kod2, onClick = { uloz(kod) }) { Text("Uložit") }
        },
        dismissButton = { TextButton(onClick = zavrit) { Text("Zrušit") } }
    )
}
