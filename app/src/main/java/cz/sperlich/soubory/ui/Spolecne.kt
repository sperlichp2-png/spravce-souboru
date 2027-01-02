@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package cz.sperlich.soubory.ui

import cz.sperlich.soubory.Prenosy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Flip
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.clickable
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import cz.sperlich.soubory.Druh
import cz.sperlich.soubory.Kos
import cz.sperlich.soubory.Misto
import cz.sperlich.soubory.Nahledy
import cz.sperlich.soubory.Nastaveni
import cz.sperlich.soubory.Nav
import cz.sperlich.soubory.Obr
import cz.sperlich.soubory.Polozka
import cz.sperlich.soubory.Prubeh
import cz.sperlich.soubory.Razeni
import cz.sperlich.soubory.Schranka
import cz.sperlich.soubory.Trezor
import cz.sperlich.soubory.Zmeny
import cz.sperlich.soubory.chybaJmena
import java.io.File

/** Šipka v liště dělá totéž co Zpět na telefonu. Dřív z vnořené složky skočila rovnou pryč. */
@Composable
fun systemoveZpet(): () -> Unit {
    val d = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    return { if (d != null) d.onBackPressed() else Nav.zpet() }
}

@Composable
fun Lista(
    titulek: String = "",
    podtitul: String? = null,
    zpet: (() -> Unit)? = systemoveZpet(),
    titulekObsah: (@Composable () -> Unit)? = null,
    akce: @Composable RowScope.() -> Unit = {}
) {
    TopAppBar(
        title = {
            if (titulekObsah != null) titulekObsah() else Column {
                Text(titulek, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (podtitul != null) Text(
                    podtitul, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        navigationIcon = {
            if (zpet != null) IconButton(onClick = zpet) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zpět") }
        },
        actions = akce
    )
}

@Composable
fun VyberLista(
    pocet: Int, zrusit: () -> Unit, vseVybrat: (() -> Unit)? = null, obratit: (() -> Unit)? = null, popis: String? = null, akce: @Composable RowScope.() -> Unit = {}
) {
    TopAppBar(
        title = {
            Column {
                Text("$pocet vybráno", maxLines = 1)
                val t = if (pocet == 1 && obratit != null) "Podrž a táhni, vybereš úsek" else popis
                if (t != null) Text(t, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        navigationIcon = { IconButton(onClick = zrusit) { Icon(Icons.Filled.Close, "Zrušit výběr") } },
        actions = {
            if (vseVybrat != null) IconButton(onClick = vseVybrat) { Icon(Icons.Filled.SelectAll, "Vybrat vše") }
            if (obratit != null) IconButton(onClick = obratit) { Icon(Icons.Filled.Flip, "Obrátit výběr") }
            akce()
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
    )
}

fun barvaDruhu(d: Druh): Color = when (d) {
    Druh.SLOZKA -> Color(0xFFE6A23C)
    Druh.OBRAZEK -> Color(0xFF8E44AD)
    Druh.VIDEO -> Color(0xFFD9363E)
    Druh.AUDIO -> Color(0xFF16A085)
    Druh.DOKUMENT -> Color(0xFF2D7DD2)
    Druh.APK -> Color(0xFF7CB342)
    Druh.ARCHIV -> Color(0xFF8D6E63)
    Druh.JINE -> Color(0xFF78909C)
}

fun ikonaDruhu(d: Druh): ImageVector = when (d) {
    Druh.SLOZKA -> Icons.Filled.Folder
    Druh.OBRAZEK -> Icons.Filled.Image
    Druh.VIDEO -> Icons.Filled.Movie
    Druh.AUDIO -> Icons.Filled.MusicNote
    Druh.DOKUMENT -> Icons.Filled.Description
    Druh.APK -> Icons.Filled.Android
    Druh.ARCHIV -> Icons.Filled.Archive
    Druh.JINE -> Icons.Filled.InsertDriveFile
}

@Composable
fun IkonaDruhu(d: Druh, modifier: Modifier = Modifier, velka: Boolean = false) {
    val b = barvaDruhu(d)
    Box(
        modifier.clip(RoundedCornerShape(12.dp)).background(b.copy(alpha = 0.15f)),
        contentAlignment = Alignment.Center
    ) { Icon(ikonaDruhu(d), null, tint = b, modifier = Modifier.size(if (velka) 44.dp else 26.dp)) }
}

/** Náhled z rychlé mezipaměti, ne celá fotka. */
@Composable
fun FotoNahled(f: File, razitko: Long, popis: String?, modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Crop) {
    val ctx = LocalContext.current
    AsyncImage(remember(f, razitko) { Nahledy.pozadavek(ctx, f, razitko) }, popis, modifier, contentScale = contentScale)
}

@Composable
fun NahledSouboru(f: File, d: Druh, modifier: Modifier = Modifier.size(44.dp), velka: Boolean = false, razitko: Long = Zmeny.verze.toLong()) {
    if (d == Druh.OBRAZEK || d == Druh.VIDEO) {
        // Ikona pod náhledem je vidět, než se načte, nebo když ho soubor nemá.
        Box(modifier.clip(RoundedCornerShape(12.dp))) {
            IkonaDruhu(d, Modifier.fillMaxSize(), velka)
            FotoNahled(f, razitko, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    } else IkonaDruhu(d, modifier, velka)
}

@Composable
fun RadekSouboru(
    nazev: String,
    popis: String,
    vybrano: Boolean,
    klik: () -> Unit,
    dlouze: () -> Unit,
    fajfka: Boolean = true,
    /** Zapnutý výběr: u nevybraných řádků je prázdné kolečko. */
    rezim: Boolean = false,
    /** Podržení řeší celý seznam (výběr tahem) a klepnutí na ikonu řádek rovnou vybere. */
    tahem: Boolean = false,
    nahled: @Composable () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 6.dp).clip(RoundedCornerShape(16.dp))
            .background(if (vybrano) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .then(
                if (tahem) Modifier.clickable(onClick = klik).semantics { selected = vybrano; onLongClick("Vybrat") { dlouze(); true } }
                else Modifier.combinedClickable(onClick = klik, onLongClick = dlouze)
            )
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(44.dp).then(if (tahem) Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = if (vybrano) "Zrušit výběr" else "Vybrat", onClick = dlouze) else Modifier),
            contentAlignment = Alignment.Center
        ) { nahled() }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(nazev, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(popis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (vybrano && fajfka) Icon(Icons.Filled.CheckCircle, "Vybráno", tint = MaterialTheme.colorScheme.primary)
        else if (rezim) Icon(Icons.Filled.RadioButtonUnchecked, null, tint = MaterialTheme.colorScheme.outline)
    }
}

@Composable
fun Nacitani(pad: PaddingValues) {
    Box(Modifier.padding(pad).fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
fun Prazdne(pad: PaddingValues, text: String) {
    Box(Modifier.padding(pad).fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun TextDialog(titulek: String, vychozi: String, ok: (String) -> Unit, zrusit: () -> Unit) {
    var text by remember { mutableStateOf(vychozi) }
    AlertDialog(
        onDismissRequest = zrusit,
        title = { Text(titulek) },
        text = {
            val chyba = chybaJmena(text.trim())
            OutlinedTextField(
                text, { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), isError = chyba != null && text.isNotEmpty(),
                supportingText = { if (chyba != null && text.isNotEmpty()) Text(chyba) }
            )
        },
        confirmButton = {
            TextButton(onClick = { ok(text.trim()) }, enabled = chybaJmena(text.trim()) == null) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = zrusit) { Text("Zrušit") } }
    )
}

@Composable
fun Potvrzeni(titulek: String, text: String, tlacitko: String, ok: () -> Unit, zrusit: () -> Unit) {
    AlertDialog(
        onDismissRequest = zrusit,
        title = { Text(titulek) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = ok) { Text(tlacitko) } },
        dismissButton = { TextButton(onClick = zrusit) { Text("Zrušit") } }
    )
}

@Composable
fun PrubehDialog() {
    if (!Prubeh.aktivni) return
    // Při zhasnutém displeji by systém dlouhou operaci mohl přerušit.
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(Prubeh.text) },
        text = {
            Column {
                if (Prubeh.podil < 0f) LinearProgressIndicator(Modifier.fillMaxWidth())
                else {
                    LinearProgressIndicator(progress = { Prubeh.podil }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    Text("${(Prubeh.podil * 100).toInt()} %")
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = { Prubeh.zruseno = true }) { Text("Zrušit") } }
    )
}

/** Běžící přenos dole na obrazovce. Nic neblokuje, aplikace jde dál používat. */
@Composable
fun PrenosyPruh() {
    val l = Prenosy.seznam
    val t = l.firstOrNull { !it.ceka } ?: l.firstOrNull() ?: return
    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
            if (t.podil < 0f) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator(progress = { t.podil }, modifier = Modifier.fillMaxWidth())
            Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                    Text(if (t.zruseno) "Ruším…" else t.text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val popis = listOfNotNull(if (t.podil >= 0f) "${(t.podil * 100).toInt()} %" else null, if (l.size > 1) "ve frontě ${l.size - 1}" else null).joinToString(" • ")
                    if (popis.isNotEmpty()) Text(popis, style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { t.zruseno = true }, enabled = !t.zruseno) { Text("Zrušit") }
            }
        }
    }
}

/** Spodní lišta, když něco čeká na uložení nebo vložení. Říká co, kam a jde z ní založit složku i změnit místo. */
@Composable
fun SchrankaLista(kam: String, povoleno: Boolean = true, novaSlozka: (() -> Unit)? = null, vlozit: () -> Unit) {
    if (Schranka.polozky.isEmpty()) return
    Surface(tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 6.dp)) {
            Text("${Schranka.sloveso}: ${Schranka.popis}", style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("Do složky: $kam", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { Schranka.vycistit() }) { Text("Zrušit") }
                TextButton(onClick = { Nav.vyberMista() }) { Text("Jiné místo") }
                Spacer(Modifier.weight(1f))
                if (novaSlozka != null) IconButton(onClick = novaSlozka, enabled = povoleno) { Icon(Icons.Filled.CreateNewFolder, "Nová složka") }
                Button(onClick = vlozit, enabled = povoleno) { Text(if (Schranka.ukladam) "Uložit sem" else if (Schranka.vyjmout) "Přesunout sem" else "Vložit sem") }
            }
        }
    }
}
