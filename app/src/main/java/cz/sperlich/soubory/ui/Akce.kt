@file:OptIn(ExperimentalFoundationApi::class)

package cz.sperlich.soubory.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.EnhancedEncryption
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import cz.sperlich.soubory.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class Akce(val ikona: ImageVector, val popis: String, val klik: () -> Unit)

/** Spodní lišta s akcemi pro vybrané položky – v dosahu palce a s popisky. */
@Composable
fun SpodniAkce(akce: List<Akce>, vice: (@Composable ColumnScope.(zavri: () -> Unit) -> Unit)? = null) {
    var menu by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 4.dp, vertical = 6.dp)) {
            akce.forEach { TlacitkoAkce(it.ikona, it.popis, Modifier.weight(1f), it.klik) }
            if (vice != null) Box(Modifier.weight(1f)) {
                TlacitkoAkce(Icons.Filled.MoreVert, "Další", Modifier.fillMaxWidth()) { menu = true }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) { vice { menu = false } }
            }
        }
    }
}

@Composable
private fun TlacitkoAkce(ikona: ImageVector, popis: String, modifier: Modifier, klik: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = klik).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(ikona, null, Modifier.size(24.dp))
        Spacer(Modifier.height(4.dp))
        Text(popis, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Cesta po složkách; klepnutím se skočí o libovolný počet úrovní výš. */
@Composable
fun Drobky(casti: List<Pair<String, () -> Unit>>) {
    val stav = rememberLazyListState()
    LaunchedEffect(casti.size) { if (casti.isNotEmpty()) stav.scrollToItem(casti.size - 1) }
    LazyRow(
        state = stav, modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        contentPadding = PaddingValues(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        itemsIndexed(casti) { i, (nazev, klik) ->
            val posledni = i == casti.lastIndex
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    nazev, maxLines = 1, style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (posledni) FontWeight.Bold else FontWeight.Normal,
                    color = if (posledni) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable(enabled = !posledni, onClick = klik)
                        .padding(horizontal = 8.dp, vertical = 10.dp)
                )
                if (!posledni) Icon(Icons.Filled.ChevronRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.outline)
            }
        }
    }
}

/** Do koše s možností vzít to zpět. */
fun doKose(ctx: Context, soubory: List<File>, hotovo: () -> Unit = {}) {
    AppScope.launch {
        val z = sPrubehem(ctx, "Přesouvám do koše…") { Kos.vyhodit(ctx, soubory) }
        Zmeny.nahlas()
        hotovo()
        if (z != null) Oznameni.ukaz(if (z.size == 1) "„${z[0].jmeno}“ je v koši" else "Do koše: ${z.size} položek", "Vrátit") {
            AppScope.launch {
                sPrubehem(ctx, "Vracím…") { Kos.obnovit(ctx, z) }
                Zmeny.nahlas()
            }
        }
    }
}

/** Vkládání do složky v telefonu; když tam stejné jméno už je, zeptá se. */
@Composable
fun rememberVlozit(cil: File, vycistit: Boolean = false): () -> Unit {
    val ctx = LocalContext.current
    var kolize by remember { mutableIntStateOf(0) }
    fun jdi(k: Kolize) {
        AppScope.launch {
            vlozitDo(ctx, cil, k)
            if (vycistit) Schranka.vycistit()
            Zmeny.nahlas()
        }
    }
    if (kolize > 0) AlertDialog(
        onDismissRequest = { kolize = 0 },
        title = { Text("Stejné jméno už tu je") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (kolize == 1) "Jedna položka má stejné jméno. Co s ní?" else "$kolize položek má stejné jméno. Co s nimi?")
                Button(onClick = { kolize = 0; jdi(Kolize.OBA) }, Modifier.fillMaxWidth()) { Text("Ponechat obě") }
                OutlinedButton(onClick = { kolize = 0; jdi(Kolize.PRESKOCIT) }, Modifier.fillMaxWidth()) { Text("Přeskočit") }
                OutlinedButton(onClick = { kolize = 0; jdi(Kolize.NAHRADIT) }, Modifier.fillMaxWidth()) { Text("Nahradit (staré do koše)") }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { kolize = 0 }) { Text("Zrušit") } }
    )
    return {
        val pol = Schranka.polozky.filterIsInstance<Polozka.Lok>()
        AppScope.launch {
            val n = withContext(Dispatchers.IO) {
                pol.count { p -> File(cil, p.f.name).let { it.exists() && it.absolutePath != p.f.absolutePath } }
            }
            if (n > 0) kolize = n else jdi(Kolize.OBA)
        }
    }
}

/** Akce pro soubory v telefonu. [druhy] = složka v druhém panelu, kam jde kopírovat rovnou, [nabidka] = po podržení první položky se ukáže nabídka. */
@Composable
fun AkceLista(vybrane: List<File>, hotovo: () -> Unit, prejmenovat: Boolean = false, druhy: File? = null, nabidka: Boolean = true) {
    val ctx = LocalContext.current
    var dialog by remember { mutableStateOf<String?>(null) }
    val vlozit = if (druhy != null) rememberVlozit(druhy, vycistit = true) else null
    val jeden = vybrane.singleOrNull()
    val dir = vybrane.firstOrNull()?.parentFile
    val vJedneSlozce = dir != null && vybrane.all { it.parentFile == dir }

    fun doSchranky(presun: Boolean) {
        Schranka.nastav(vybrane.map { Polozka.Lok(it) }, presun)
        if (vlozit != null) vlozit() else hotovo()
    }
    fun smazat() {
        val s = vybrane.toList()
        doKose(ctx, s, hotovo)
    }

    val hlavni = listOf(
        Akce(Icons.Filled.ContentCopy, "Kopírovat") { doSchranky(false) },
        Akce(if (druhy != null) Icons.AutoMirrored.Filled.DriveFileMove else Icons.Filled.ContentCut, "Přesunout") { doSchranky(true) },
        Akce(Icons.Filled.Delete, "Smazat") {
            if (vybrane.any { File(it, Zamek.SLOZKA).isDirectory }) dialog = "zamcena" else smazat()
        },
        Akce(Icons.Filled.Share, "Sdílet") { sdilet(ctx, vybrane) },
    )
    val doTrezoru = Akce(Icons.Filled.Lock, "Přesunout do trezoru") {
        Trezor.cekajici = vybrane.toList(); hotovo(); Nav.jdi(Obr.Trezor)
    }
    val dalsi = buildList {
        if (prejmenovat && vJedneSlozce) add(Akce(Icons.Filled.DriveFileRenameOutline, if (jeden != null) "Přejmenovat" else "Hromadně přejmenovat") {
            dialog = if (jeden != null) "prejmenovat" else "hromadne"
        })
        if (jeden != null && jeden.isFile) add(Akce(Icons.AutoMirrored.Filled.OpenInNew, "Otevřít v…") { otevrit(ctx, jeden, vyber = true) })
        if (jeden != null && jeden.isDirectory) {
            val ma = jeden.absolutePath in Nastaveni.oblibene
            add(Akce(Icons.Filled.Star, if (ma) "Odebrat z oblíbených" else "Přidat do oblíbených") { Nastaveni.prepniOblibene(jeden); hotovo() })
            add(Akce(Icons.Filled.EnhancedEncryption, "Zamknout složku") { val m = Misto.Lok(jeden); hotovo(); Nav.jdi(Obr.Zamek(m)) })
        }
        if (vJedneSlozce) add(Akce(Icons.Filled.FolderZip, "Zabalit do ZIP") { dialog = "zip" })
        add(Akce(Icons.Filled.Info, "Vlastnosti") { dialog = "vlastnosti" })
    }

    SpodniAkce(hlavni) { zavri ->
        (listOf(doTrezoru) + dalsi).forEach { x ->
            DropdownMenuItem(text = { Text(x.popis) }, leadingIcon = { Icon(x.ikona, null) }, onClick = { zavri(); x.klik() })
        }
    }
    // Lišta vzniká s prvním podržením; další položky už se jen přidávají do výběru bez nabídky.
    var otevrena by remember { mutableStateOf(nabidka && vybrane.size == 1) }
    if (otevrena && jeden != null) Dialog(onDismissRequest = { otevrena = false }) {
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
                Text(
                    jeden.name, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                (listOf(doTrezoru) + hlavni + dalsi).forEach { x ->
                    Row(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { otevrena = false; x.klik() }.padding(horizontal = 24.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(x.ikona, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(20.dp))
                        Text(x.popis, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                TextButton(onClick = { otevrena = false }, Modifier.align(Alignment.End).padding(end = 12.dp)) { Text("Vybrat další položky") }
            }
        }
    }

    when (dialog) {
        "zamcena" -> Potvrzeni(
            "Smazat zamčenou složku?", "Je v ní zašifrovaný obsah i klíč. Přesune se do koše; po vysypání koše ho nikdo neobnoví.", "Do koše",
            ok = { dialog = null; smazat() }, zrusit = { dialog = null }
        )
        "prejmenovat" -> if (jeden != null) TextDialog("Přejmenovat", jeden.name, ok = { jmeno ->
            dialog = null
            AppScope.launch {
                val chyba = withContext(Dispatchers.IO) {
                    val c = File(jeden.parentFile, jmeno)
                    when {
                        c.exists() && !c.name.equals(jeden.name, true) -> "Tohle jméno už existuje"
                        !jeden.renameTo(c) -> "Přejmenování se nepodařilo"
                        else -> { Soubory.ohlasit(ctx, listOf(jeden, c)); null }
                    }
                }
                if (chyba != null) zprava(ctx, chyba)
                Zmeny.nahlas(); hotovo()
            }
        }, zrusit = { dialog = null })
        "hromadne" -> if (dir != null) HromadnePrejmenovani(dir, vybrane, zavrit = { dialog = null }) { dialog = null; hotovo() }
        "vlastnosti" -> Vlastnosti(vybrane) { dialog = null }
        "zip" -> if (dir != null) TextDialog("Zabalit do ZIP", (jeden?.nameWithoutExtension ?: dir.name.ifBlank { "Archiv" }) + ".zip", ok = { j ->
            dialog = null
            val s = vybrane.toList()
            AppScope.launch {
                val z = sPrubehem(ctx, "Balím a kontroluji…") {
                    Archiv.zabal(s, dir, if (j.endsWith(".zip", true)) j else "$j.zip") { h, c -> Prubeh.krok(h, c) }.also { Soubory.ohlasit(ctx, listOf(it)) }
                }
                if (z != null) Oznameni.ukaz("Hotovo: ${z.name}")
                Zmeny.nahlas(); hotovo()
            }
        }, zrusit = { dialog = null })
    }
}

@Composable
private fun RadekVlastnosti(popis: String, hodnota: String) {
    Column {
        Text(popis, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(hodnota, style = MaterialTheme.typography.bodyMedium)
    }
}

fun kopirovatText(ctx: Context, text: String) {
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("text", text))
    zprava(ctx, "Zkopírováno")
}

@Composable
fun Vlastnosti(soubory: List<File>, zavrit: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val jeden = soubory.singleOrNull()
    val info by produceState<Triple<Long, Int, Int>?>(null, soubory) {
        value = withContext(Dispatchers.IO) {
            var v = 0L; var f = 0; var d = 0
            soubory.forEach { s -> s.walkTopDown().forEach { if (it.isFile) { v += it.length(); f++ } else if (it != s) d++ } }
            Triple(v, f, d)
        }
    }
    var otisk by remember { mutableStateOf<String?>(null) }
    var pocitam by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = zavrit,
        title = { Text(jeden?.name ?: "${soubory.size} položek", maxLines = 3, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                RadekVlastnosti("Velikost", info?.let { "${velikost(it.first)} (${it.first} B)" } ?: "Počítám…")
                if (jeden == null || jeden.isDirectory) RadekVlastnosti("Obsahuje", info?.let { "Souborů: ${it.second}, složek: ${it.third}" } ?: "Počítám…")
                if (jeden != null) {
                    RadekVlastnosti("Změněno", datumText(jeden.lastModified()))
                    if (jeden.isFile) RadekVlastnosti("Typ", mimeJmena(jeden.name))
                    RadekVlastnosti("Umístění", jeden.absolutePath)
                    TextButton(onClick = { kopirovatText(ctx, jeden.absolutePath) }) { Text("Kopírovat cestu") }
                    if (jeden.isFile) {
                        val o = otisk
                        if (o != null) {
                            RadekVlastnosti("SHA-256", o)
                            TextButton(onClick = { kopirovatText(ctx, o) }) { Text("Kopírovat otisk") }
                        } else TextButton(enabled = !pocitam, onClick = {
                            pocitam = true
                            scope.launch {
                                otisk = withContext(Dispatchers.IO) { runCatching { otiskSouboru(jeden) }.getOrElse { "Soubor nejde přečíst" } }
                                pocitam = false
                            }
                        }) { Text(if (pocitam) "Počítám otisk…" else "Spočítat otisk SHA-256") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = zavrit) { Text("Zavřít") } }
    )
}

@Composable
private fun HromadnePrejmenovani(dir: File, soubory: List<File>, zavrit: () -> Unit, hotovo: () -> Unit) {
    val ctx = LocalContext.current
    var vzor by remember { mutableStateOf("{nazev}") }
    var najit by remember { mutableStateOf("") }
    var nahradit by remember { mutableStateOf("") }
    var od by remember { mutableStateOf("1") }
    val vstup = remember(soubory) {
        val f = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        soubory.sortedWith(compareBy(PRIROZENE) { it.name }).map { it.name to f.format(Date(it.lastModified())) }
    }
    val existujici by produceState(emptySet<String>(), dir) { value = withContext(Dispatchers.IO) { dir.list()?.toSet().orEmpty() } }
    val plan = remember(vzor, najit, nahradit, od, vstup, existujici) {
        navrhPrejmenovani(vstup, existujici, vzor, najit, nahradit, od.toIntOrNull() ?: 1)
    }
    val chyba = plan.firstOrNull { it.chyba != null }
    AlertDialog(
        onDismissRequest = zavrit,
        title = { Text("Přejmenovat ${soubory.size} položek") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(vzor, { vzor = it }, label = { Text("Nový název") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("{nazev}" to "název", "{n}" to "číslo", "{datum}" to "datum").forEach { (z, p) ->
                        AssistChip(onClick = { vzor += z }, label = { Text("+ $p") })
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(najit, { najit = it }, label = { Text("Najít") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(nahradit, { nahradit = it }, label = { Text("Nahradit") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                OutlinedTextField(
                    od, { od = it.filter(Char::isDigit).take(6) }, label = { Text("Číslovat od") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth()
                )
                plan.take(3).forEach { p ->
                    Text("${p.z}\n→ ${p.na}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (chyba != null) Text("${chyba.na}: ${chyba.chyba}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Button(enabled = chyba == null && plan.any { it.z != it.na }, onClick = {
                val p = plan
                zavrit()
                AppScope.launch {
                    val ok = sPrubehem(ctx, "Přejmenovávám…") {
                        proved(dir, p)
                        Soubory.ohlasit(ctx, p.flatMap { listOf(File(dir, it.z), File(dir, it.na)) })
                        true
                    }
                    Zmeny.nahlas()
                    if (ok == true) { Oznameni.ukaz("Přejmenováno: ${p.size}"); hotovo() }
                }
            }) { Text("Přejmenovat") }
        },
        dismissButton = { TextButton(onClick = zavrit) { Text("Zrušit") } }
    )
}
