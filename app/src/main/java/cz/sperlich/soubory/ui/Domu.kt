package cz.sperlich.soubory.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.sperlich.soubory.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Všechno, co domovská obrazovka ukazuje. Oddělené od kreslení, aby šla obrazovka testovat. */
data class DomuData(
    val svazky: List<Svazek> = emptyList(),
    val rozdeleni: List<Pair<Druh, Long>> = emptyList(),
    val fotky: List<File> = emptyList(),
    val kos: Long? = null,
)

private val stavDomu = LazyListState()
internal var posledniData by mutableStateOf(DomuData())

@Composable
fun DomuObr() {
    val ctx = LocalContext.current
    LaunchedEffect(Zmeny.verze) {
        posledniData = withContext(Dispatchers.IO) {
            posledniData.copy(svazky = Uloziste.svazky(ctx), fotky = runCatching { Uloziste.posledniFotky(ctx, 20).map { it.soubor } }.getOrDefault(emptyList()))
        }
        posledniData = withContext(Dispatchers.IO) {
            DomuData(
                posledniData.svazky,
                runCatching { Uloziste.rozdeleni(ctx) }.getOrDefault(emptyList()),
                posledniData.fotky,
                runCatching { Kos.velikost(ctx) }.getOrNull()
            )
        }
        // Galerie se připraví dopředu, ať se otevře hned.
        withContext(Dispatchers.IO) { runCatching { Uloziste.pamet[MediaDruh.POSLEDNI.name] = Uloziste.posledniFotky(ctx) } }
    }
    DomuObsah(posledniData)
}

@Composable
fun DomuObsah(d: DomuData) {
    val hlavni = d.svazky.firstOrNull { !it.vymenny }
    Scaffold { pad ->
        LazyColumn(
            Modifier.fillMaxSize(), state = stavDomu,
            contentPadding = PaddingValues(16.dp, pad.calculateTopPadding() + 8.dp, 16.dp, pad.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { Menu.otevrit() }) { Icon(Icons.Filled.Menu, "Menu") }
                    Text("Soubory", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
                    IconButton(onClick = { Nav.jdi(Obr.Moznosti) }) { Icon(Icons.Filled.Settings, "Nastavení") }
                }
            }
            item {
                Row(
                    Modifier.fillMaxWidth().clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .clickable(role = Role.Button) { hlavni?.let { Nav.jdi(Obr.Hledani(it.cesta, it.nazev)) } }
                        .padding(horizontal = 18.dp, vertical = 15.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(12.dp))
                    Text("Hledat v telefonu", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                }
            }
            items(d.svazky, key = { it.cesta.path }) { sv -> KartaUloziste(sv, if (sv.vymenny) emptyList() else d.rozdeleni) }

            item { Kategorie(d) }

            if (d.fotky.isNotEmpty()) item {
                Column {
                    Nadpis("Poslední fotky", "Zobrazit vše") { Nav.jdi(Obr.Media("Galerie", MediaDruh.POSLEDNI)) }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(d.fotky, key = { it.path }) { f ->
                            Box(
                                Modifier.size(92.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                                    .clickable { Nav.jdi(Obr.Prohlizec(d.fotky, d.fotky.indexOf(f))) }
                            ) {
                                FotoNahled(f, 0, f.name, Modifier.fillMaxSize())
                                if (druhJmena(f.name) == Druh.VIDEO) Icon(
                                    Icons.Filled.PlayCircle, null, Modifier.align(Alignment.BottomStart).padding(6.dp).size(20.dp), tint = Color.White
                                )
                            }
                        }
                    }
                }
            }

            val oblibene = Nastaveni.oblibene.map { Cesta(it) }
            if (oblibene.isNotEmpty()) item {
                Skupina("Oblíbené") {
                    oblibene.take(5).forEach { c ->
                        RadekMista(Icons.Filled.Star, MaterialTheme.colorScheme.tertiary, c.nazev, c.popis(d.svazky)) { c.otevrit(d.svazky) }
                    }
                    if (oblibene.size > 5) RadekMista(Icons.Filled.MoreHoriz, MaterialTheme.colorScheme.tertiary, "Všechny oblíbené", "${oblibene.size}") { Menu.otevrit(1) }
                }
            }
            item {
                Skupina("Síť a soukromí") {
                    PripojeniUloziste.seznam.forEach { p ->
                        RadekMista(Icons.Filled.Dns, MaterialTheme.colorScheme.primary, p.nazev, p.host) { Nav.jdi(Obr.Nas(p)) }
                    }
                    RadekMista(
                        if (PripojeniUloziste.seznam.isEmpty()) Icons.Filled.Dns else Icons.Filled.Tune, MaterialTheme.colorScheme.primary,
                        if (PripojeniUloziste.seznam.isEmpty()) "Připojit NAS" else "Spravovat připojení", "SFTP"
                    ) { Nav.jdi(Obr.NasSeznam) }
                    RadekMista(
                        Icons.Filled.Backup, MaterialTheme.colorScheme.primary, "Zálohy",
                        when {
                            Zalohy.behy.isNotEmpty() -> "Právě zálohuji"
                            Zalohy.ulohy.isEmpty() -> "Kopírovat složky na NAS nebo SD kartu"
                            Zalohy.ulohy.any { u -> Zalohy.stavy[u.id]?.ok == false } -> "Poslední záloha se nepovedla"
                            else -> Zalohy.stavy.values.maxOfOrNull { it.posledniOk }?.takeIf { it > 0 }?.let { "Naposledy ${datumText(it)}" } ?: "Ještě neproběhla"
                        }
                    ) { Nav.jdi(Obr.Zalohy) }
                    RadekMista(
                        if (Trezor.odemceno) Icons.Filled.LockOpen else Icons.Filled.Lock, MaterialTheme.colorScheme.primary,
                        "Trezor", if (Trezor.odemceno) "Odemčený" else "Zamčený"
                    ) { Nav.jdi(Obr.Trezor) }
                }
            }
            if (hlavni != null) item {
                Skupina("Nástroje") {
                    RadekMista(Icons.Filled.PieChart, MaterialTheme.colorScheme.secondary, "Uvolnit místo", "Největší složky, velké soubory, duplicity") {
                        Nav.jdi(Obr.Rozbor(hlavni.cesta))
                    }
                    RadekMista(Icons.Filled.VerticalSplit, MaterialTheme.colorScheme.secondary, "Dva panely", if (PripojeniUloziste.seznam.isEmpty()) "Kopírování z jedné složky do druhé" else "Telefon a NAS vedle sebe") {
                        Nav.jdi(Obr.DvaPanely(Obr.Slozka(hlavni.cesta, hlavni.nazev), druhyPanel()))
                    }
                }
            }
        }
    }
}

@Composable
private fun Nadpis(text: String, odkaz: String? = null, klik: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).padding(start = 4.dp))
        if (odkaz != null) TextButton(onClick = klik) { Text(odkaz) }
    }
}

@Composable
internal fun Skupina(nazev: String, obsah: @Composable ColumnScope.() -> Unit) {
    Column {
        Nadpis(nazev)
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerLow) { Column(content = obsah) }
    }
}

@Composable
internal fun RadekMista(ikona: ImageVector, barva: Color, nazev: String, popis: String, klik: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = klik).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(ikona, null, tint = barva)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(nazev, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (popis.isNotEmpty()) Text(popis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Filled.ChevronRight, null, tint = MaterialTheme.colorScheme.outline)
    }
}

private fun popisDruhu(d: Druh) = when (d) {
    Druh.OBRAZEK -> "Obrázky"
    Druh.VIDEO -> "Videa"
    Druh.AUDIO -> "Audio"
    Druh.DOKUMENT -> "Dokumenty"
    else -> "Ostatní"
}

/** Karta úložiště: kolik je volno a z čeho se skládá zaplněná část. */
@Composable
private fun KartaUloziste(sv: Svazek, rozdeleni: List<Pair<Druh, Long>>) {
    val pouzito = sv.celkem - sv.volno
    val zname = rozdeleni.filter { it.second > sv.celkem / 200 }
    val casti = if (zname.isEmpty()) listOf(Druh.JINE to pouzito) else zname + (Druh.JINE to (pouzito - zname.sumOf { it.second }).coerceAtLeast(0))
    Surface(
        onClick = { Nav.jdi(Obr.Slozka(sv.cesta, sv.nazev)) }, shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (sv.vymenny) Icons.Filled.SdCard else Icons.Filled.Smartphone, null)
                Spacer(Modifier.width(12.dp))
                Text(sv.nazev, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Icon(Icons.Filled.ChevronRight, null)
            }
            Spacer(Modifier.height(14.dp))
            Text("${velikost(sv.volno)} volných", style = MaterialTheme.typography.headlineSmall)
            Text("Zaplněno ${velikost(pouzito)} z ${velikost(sv.celkem)}", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.fillMaxWidth().height(12.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.12f)),
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                casti.forEach { (d, v) ->
                    val p = v.toFloat() / sv.celkem.coerceAtLeast(1)
                    if (p > 0.004f) Box(Modifier.fillMaxHeight().weight(p).background(barvaDruhu(d)))
                }
                val volno = sv.volno.toFloat() / sv.celkem.coerceAtLeast(1)
                if (volno > 0.001f) Spacer(Modifier.weight(volno))
            }
            if (zname.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    casti.forEach { (d, v) ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(9.dp).clip(CircleShape).background(barvaDruhu(d)))
                            Spacer(Modifier.width(6.dp))
                            Text("${popisDruhu(d)} ${velikost(v)}", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Kategorie(d: DomuData) {
    data class K(val i: ImageVector, val b: Color, val n: String, val p: String?, val o: () -> Obr)
    val vse = listOf(
        K(Icons.Filled.Image, barvaDruhu(Druh.OBRAZEK), "Galerie", null) { Obr.Media("Galerie", MediaDruh.POSLEDNI) },
        K(Icons.Filled.Movie, barvaDruhu(Druh.VIDEO), "Videa", null) { Obr.Media("Videa", MediaDruh.VIDEA) },
        K(Icons.Filled.MusicNote, barvaDruhu(Druh.AUDIO), "Audio", null) { Obr.Seznam("Audio", SeznamDruh.AUDIO) },
        K(Icons.Filled.Description, barvaDruhu(Druh.DOKUMENT), "Dokumenty", null) { Obr.Seznam("Dokumenty", SeznamDruh.DOKUMENTY) },
        K(Icons.Filled.Download, barvaDruhu(Druh.SLOZKA), "Stažené", null) { Obr.Slozka(Uloziste.stazene(), "Stažené") },
        K(Icons.Filled.History, Color(0xFF26A69A), "Poslední", null) { Obr.Seznam("Poslední soubory", SeznamDruh.POSLEDNI) },
        K(Icons.Filled.Apps, barvaDruhu(Druh.APK), "Aplikace", null) { Obr.Aplikace },
        K(Icons.Filled.Delete, Color(0xFF1E88E5), "Koš", d.kos?.takeIf { it > 0 }?.let { velikost(it) }) { Obr.Kos },
    )
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        vse.chunked(4).forEach { rada ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rada.forEach { k ->
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(20.dp)).clickable(role = Role.Button) { Nav.jdi(k.o()) }.padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(Modifier.size(56.dp).clip(RoundedCornerShape(18.dp)).background(k.b.copy(alpha = 0.16f)).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                            Icon(k.i, null, tint = k.b, modifier = Modifier.size(28.dp))
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(k.n, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                        if (k.p != null) Text(k.p, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
