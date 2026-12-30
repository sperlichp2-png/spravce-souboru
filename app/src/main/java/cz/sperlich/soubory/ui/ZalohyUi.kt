package cz.sperlich.soubory.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.sperlich.soubory.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private fun kratce(cesta: String): String {
    val sv = posledniData.svazky.firstOrNull { cesta == it.cesta.path || cesta.startsWith(it.cesta.path + "/") }
    return when {
        cesta == Trezor.slozka.path -> "Trezor (zašifrovaný)"
        sv != null -> sv.nazev + cesta.removePrefix(sv.cesta.path).replace("/", " › ")
        else -> cesta
    }
}

private fun kamText(u: Uloha) = if (u.nas == null) kratce(u.cil) else "NAS ${PripojeniUloziste.najdi(u.nas)?.nazev ?: "(smazaný)"}: ${u.cil}"

private fun planText(u: Uloha) = if (u.plan == Plan.RUCNE) u.plan.popis else "${u.plan.popis} po ${u.hodina}:00" + if (u.jenNabijeni) ", při nabíjení" else ""

@Composable
fun ZalohyObr() {
    val ctx = LocalContext.current
    var obnovit by remember { mutableStateOf<Uloha?>(null) }
    var smazat by remember { mutableStateOf<Uloha?>(null) }
    Scaffold(
        topBar = { Lista("Zálohy") },
        floatingActionButton = { ExtendedFloatingActionButton({ Text("Nová záloha") }, { Icon(Icons.Filled.Add, "Nová záloha") }, { Nav.jdi(Obr.ZalohaUprava(null)) }) }
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (Zalohy.ulohy.isEmpty()) item {
                Text(
                    "Vyber složku v telefonu a kam se má kopírovat: na NAS nebo SD kartu. Nové a změněné soubory se tam pak nahrají ručně nebo podle plánu.\n\n" +
                        "Záloha v cíli nikdy nic nemaže. Co smažeš v telefonu, v záloze zůstane, a přepsaný soubor se odloží do složky ${CilZalohy.VERZE}.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (Zalohy.ulohy.any { it.plan != Plan.RUCNE }) item(key = "baterie") { Baterie() }
            items(Zalohy.ulohy, key = { it.id }) { u -> KartaZalohy(u, { obnovit = u }) { smazat = u } }
        }
    }
    obnovit?.let { u ->
        Potvrzeni(
            "Obnovit chybějící soubory?",
            "Ze zálohy „${u.nazev}“ se do telefonu vrátí soubory, které v něm nejsou, i ty, které jsi smazal schválně. Existující soubory zůstanou, jak jsou.", "Obnovit",
            ok = { obnovit = null; Zalohy.spust(ctx, u.id, obnovit = true) }, zrusit = { obnovit = null }
        )
    }
    smazat?.let { u ->
        Potvrzeni(
            "Smazat zálohu ze seznamu?", "Přestane se spouštět. Soubory v telefonu ani už zálohované soubory se nesmažou.", "Smazat",
            ok = { smazat = null; Zalohy.smaz(ctx, u.id) }, zrusit = { smazat = null }
        )
    }
}

@Composable
private fun KartaZalohy(u: Uloha, obnovit: () -> Unit, smazat: () -> Unit) {
    val ctx = LocalContext.current
    val beh = Zalohy.behy[u.id]
    val stav = Zalohy.stavy[u.id]
    var menu by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(u.nazev, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Možnosti zálohy ${u.nazev}") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Otevřít zálohu") }, {
                            menu = false
                            val p = u.nas?.let { PripojeniUloziste.najdi(it) }
                            when {
                                u.nas == null -> Nav.jdi(Obr.Slozka(File(u.cil), u.nazev))
                                p != null -> Nav.jdi(Obr.Nas(p).also { it.dir = u.cil })
                                else -> Oznameni.ukaz("Připojení k NAS už neexistuje")
                            }
                        })
                        DropdownMenuItem({ Text("Obnovit chybějící soubory") }, { menu = false; obnovit() }, enabled = beh == null)
                        DropdownMenuItem({ Text("Upravit") }, { menu = false; Nav.jdi(Obr.ZalohaUprava(u)) }, enabled = beh == null)
                        DropdownMenuItem({ Text("Smazat") }, { menu = false; smazat() })
                    }
                }
            }
            Column(Modifier.padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Z: ${kratce(u.zdroj)}", style = MaterialTheme.typography.bodyMedium)
                Text("Do: ${kamText(u)}", style = MaterialTheme.typography.bodyMedium)
                Text(planText(u), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (beh != null) {
                    Text(beh.text, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (beh.podil >= 0) LinearProgressIndicator({ beh.podil }, Modifier.fillMaxWidth()) else LinearProgressIndicator(Modifier.fillMaxWidth())
                } else if (stav != null) {
                    Text(
                        "${datumText(stav.kdy)}: ${stav.text}", style = MaterialTheme.typography.bodySmall,
                        color = if (stav.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                    if (!stav.ok) Text(
                        if (stav.posledniOk > 0) "Naposledy v pořádku: ${datumText(stav.posledniOk)}" else "Ještě nikdy nedoběhla celá",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else Text("Ještě neproběhla", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (beh != null) OutlinedButton({ Zalohy.zastav(ctx, u.id) }) { Text("Zastavit") }
                else Button({ Zalohy.spust(ctx, u.id) }) { Text("Zálohovat teď") }
            }
        }
    }
}

/** Xiaomi aplikace na pozadí ráda ukončuje, bez výjimky by se plán nespustil. */
@SuppressLint("BatteryLife")
@Composable
private fun Baterie() {
    val ctx = LocalContext.current
    fun vyjimka() = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    var ma by remember { mutableStateOf(vyjimka()) }
    val okno = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { ma = vyjimka() }
    fun otevri(akce: String) = try {
        okno.launch(Intent(akce, Uri.parse("package:" + ctx.packageName)))
    } catch (e: ActivityNotFoundException) {
        zprava(ctx, "Tohle nastavení telefon nemá")
    }
    if (ma) return
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Aby plán fungoval", style = MaterialTheme.typography.titleSmall)
            Text("Telefon jinak zálohu na pozadí zastaví. Povol aplikaci běh na pozadí a na Xiaomi zapni v podrobnostech aplikace i „Automatické spouštění“.", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ otevri(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) }) { Text("Povolit") }
                TextButton({ otevri(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }) { Text("Podrobnosti aplikace") }
            }
        }
    }
}

@Composable
private fun Nadpisek(t: String) = Text(t, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ZalohaUpravaObr(o: Obr.ZalohaUprava) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val svazky = posledniData.svazky
    val hlavni = remember { android.os.Environment.getExternalStorageDirectory() }
    var vyber by remember { mutableStateOf<String?>(null) }
    var hledam by remember { mutableStateOf(false) }
    val povoleni = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val nazev = when (o.zdroj) { "" -> ""; Trezor.slozka.path -> "Trezor"; File(hlavni, "DCIM").path -> "Fotky a videa"; hlavni.path -> "Celý telefon"; else -> File(o.zdroj).name }

    /** Navrhne složku v cíli. Domovskou složku NAS je potřeba zjistit po síti. */
    fun navrhni() {
        if (o.rucniCil || o.zdroj.isEmpty()) return
        val nas = o.nas
        if (nas == null) { svazky.firstOrNull { it.vymenny }?.let { o.cil = File(it.cesta, "Zaloha telefonu/$nazev").path }; return }
        val p = PripojeniUloziste.najdi(nas) ?: return
        val n = nazev
        hledam = true
        scope.launch {
            val d = withContext(Dispatchers.IO) { runCatching { Nas.domov(ctx, p) } }
            hledam = false
            if (o.nas == nas && !o.rucniCil) d.onSuccess { o.cil = Nas.spoj(it, "Zaloha telefonu/$n") }.onFailure { o.cil = ""; zprava(ctx, chybaText(it)) }
        }
    }
    LaunchedEffect(o.zdroj, o.nas) { navrhni() }
    BackHandler(vyber != null) { vyber = null }

    Scaffold(topBar = { Lista(if (o.puvodni == null) "Nová záloha" else "Upravit zálohu") }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Nadpisek("Co zálohovat")
            val nabidka = remember {
                listOf("Fotky a videa" to File(hlavni, "DCIM"), "Obrázky" to File(hlavni, "Pictures"), "Dokumenty" to File(hlavni, "Documents"), "Stažené" to Uloziste.stazene(),
                    "WhatsApp" to File(hlavni, "Android/media/com.whatsapp/WhatsApp/Media"), "Trezor" to Trezor.slozka).filter { it.second.isDirectory }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                nabidka.forEach { (n, f) -> FilterChip(o.zdroj == f.path, { o.zdroj = f.path }, { Text(n) }) }
                FilterChip(o.zdroj.isNotEmpty() && nabidka.none { it.second.path == o.zdroj }, { vyber = "zdroj" }, { Text("Jiná složka…") })
            }
            if (o.zdroj.isNotEmpty()) Text(kratce(o.zdroj), style = MaterialTheme.typography.bodyMedium)
            if (o.zdroj == Trezor.slozka.path) Text("Soubory jsou i v záloze zašifrované. K obnovení budeš potřebovat kód Trezoru.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            Nadpisek("Kam")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PripojeniUloziste.seznam.forEach { p -> FilterChip(o.nas == p.id, { o.rucniCil = false; o.cil = ""; o.nas = p.id }, { Text("NAS ${p.nazev}") }) }
                if (svazky.any { it.vymenny }) FilterChip(o.nas == null, { o.rucniCil = false; o.cil = ""; o.nas = null; navrhni() }, { Text("SD karta") })
            }
            if (PripojeniUloziste.seznam.isEmpty()) TextButton({ Nav.jdi(Obr.NasSeznam) }) { Text("Připojit NAS") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (hledam) "Zjišťuji složku na NAS…" else o.cil.ifEmpty { "Složka není vybraná" }, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton({ vyber = "cil" }, enabled = o.nas != null || svazky.any { it.vymenny }) { Text("Změnit") }
            }

            Nadpisek("Kdy")
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Plan.entries.forEach { p -> FilterChip(o.plan == p, { o.plan = p }, { Text(p.popis) }) }
            }
            if (o.plan != Plan.RUCNE) {
                Text("Po ${o.hodina}:00. Přesný čas určuje telefon, může to být i o něco později.", style = MaterialTheme.typography.bodyMedium)
                Slider(o.hodina.toFloat(), { o.hodina = Math.round(it) }, valueRange = 0f..23f, steps = 22)
                Prepinac("Jen při nabíjení", "Šetří baterii", o.jenNabijeni) { o.jenNabijeni = it }
            }
            if (o.nas != null) Prepinac("Jen přes Wi-Fi", "Přes mobilní data se nic nenahraje", o.jenWifi) { o.jenWifi = it }

            val chyba = Zalohy.kontrolaCest(o.zdroj, o.nas, o.cil)
            if (chyba != null && o.zdroj.isNotEmpty() && !hledam) Text(chyba, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            Button(enabled = chyba == null && !hledam, modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp), onClick = {
                val s = o.puvodni
                Zalohy.uloz(ctx, Uloha(s?.id ?: UUID.randomUUID().toString(), nazev, o.zdroj, o.nas, o.cil, o.plan, o.hodina, o.jenWifi, o.jenNabijeni, s?.vytvoreno ?: System.currentTimeMillis()))
                if (o.plan != Plan.RUCNE && Build.VERSION.SDK_INT >= 33) povoleni.launch(Manifest.permission.POST_NOTIFICATIONS)
                Nav.zpet()
            }) { Text("Uložit zálohu") }
        }
    }
    when (vyber) {
        "zdroj" -> VyberSlozky(null, o.zdroj.ifEmpty { hlavni.path }, { vyber = null }) { o.zdroj = it; vyber = null }
        "cil" -> VyberSlozky(
            o.nas?.let { PripojeniUloziste.najdi(it) },
            if (o.nas == null) svazky.firstOrNull { it.vymenny }?.cesta?.path ?: hlavni.path else o.cil.takeIf { o.rucniCil } ?: "", { vyber = null }
        ) { o.rucniCil = true; o.cil = it; vyber = null }
    }
}

/** Výběr složky v telefonu, nebo na NAS ([p]). Prázdný [start] = výchozí složka NAS. */
@Composable
fun VyberSlozky(p: Pripojeni?, start: String, zavrit: () -> Unit, ok: (String) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var dir by remember { mutableStateOf(start) }
    var obnova by remember { mutableIntStateOf(0) }
    var nova by remember { mutableStateOf(false) }
    val koreny = posledniData.svazky.map { it.cesta.path }
    // null = načítá se
    val obsah by produceState<kotlin.Result<List<Pair<String, String>>>?>(null, dir, obnova) {
        value = null
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (p != null) {
                    if (dir.isEmpty()) dir = Nas.domov(ctx, p)
                    Nas.seznam(ctx, p, dir).filter { it.slozka }.map { it.jmeno to it.cesta }
                } else if (dir.isEmpty()) posledniData.svazky.map { it.nazev to it.cesta.path }
                else (File(dir).listFiles() ?: throw ChybaProCloveka("Složku systém nedovolí otevřít")).filter { it.isDirectory && !it.name.startsWith(".") }
                    .sortedWith(compareBy(PRIROZENE) { it.name }).map { it.name to it.path }
            }
        }
    }
    val nahoru = when {
        p != null -> dir.takeIf { it.isNotEmpty() && it != "/" }?.let { Nas.rodic(it) }
        dir.isEmpty() -> null
        dir in koreny -> ""
        else -> File(dir).parent
    }
    AlertDialog(
        onDismissRequest = zavrit,
        title = { Text(dir.trimEnd('/').substringAfterLast('/').let { n -> if (p == null && dir in koreny) kratce(dir) else n }.ifEmpty { p?.nazev ?: "Vyber složku" }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                val r = obsah
                LazyColumn(Modifier.fillMaxWidth().height(320.dp)) {
                    if (nahoru != null) item { RadekSlozky("O úroveň výš", Icons.Filled.ArrowUpward) { dir = nahoru } }
                    if (r == null) item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                    r?.exceptionOrNull()?.let { e -> item { Text(chybaText(e), color = MaterialTheme.colorScheme.error) } }
                    items(r?.getOrNull().orEmpty(), key = { it.second }) { (n, c) -> RadekSlozky(n, Icons.Filled.Folder) { dir = c } }
                }
                TextButton({ nova = true }, enabled = r?.isSuccess == true && dir.isNotEmpty()) { Text("Nová složka") }
            }
        },
        confirmButton = { Button({ ok(dir) }, enabled = obsah?.isSuccess == true && dir.isNotEmpty()) { Text("Vybrat tuhle") } },
        dismissButton = { TextButton(zavrit) { Text("Zrušit") } }
    )
    if (nova) TextDialog("Nová složka", "", ok = { j ->
        nova = false
        scope.launch {
            val v = withContext(Dispatchers.IO) {
                runCatching { if (p != null) Nas.novaSlozka(ctx, p, dir, j) else if (!File(dir, j).mkdir()) throw ChybaProCloveka("Složku nejde vytvořit") }
            }
            v.onSuccess { dir = Nas.spoj(dir, j) }.onFailure { zprava(ctx, chybaText(it)); obnova++ }
        }
    }, zrusit = { nova = false })
}

@Composable
private fun RadekSlozky(nazev: String, ikona: androidx.compose.ui.graphics.vector.ImageVector, klik: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = klik).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(ikona, null, tint = barvaDruhu(Druh.SLOZKA))
        Spacer(Modifier.width(16.dp))
        Text(nazev, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
