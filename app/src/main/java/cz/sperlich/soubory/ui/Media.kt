@file:OptIn(ExperimentalFoundationApi::class)

package cz.sperlich.soubory.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cz.sperlich.soubory.Druh
import cz.sperlich.soubory.MSoubor
import cz.sperlich.soubory.Nastaveni
import cz.sperlich.soubory.Nav
import cz.sperlich.soubory.Obr
import cz.sperlich.soubory.Uloziste
import cz.sperlich.soubory.Zmeny
import cz.sperlich.soubory.denKlic
import cz.sperlich.soubory.denText
import cz.sperlich.soubory.druhJmena
import cz.sperlich.soubory.polozek
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

enum class MediaDruh { POSLEDNI, OBRAZKY, VIDEA }

@Composable
fun MediaObr(o: Obr.Media) {
    val ctx = LocalContext.current
    var obnova by remember { mutableIntStateOf(0) }
    fun nacti(limit: Int) = when (o.druh) {
        MediaDruh.POSLEDNI -> Uloziste.posledniFotky(ctx, limit)
        MediaDruh.OBRAZKY -> Uloziste.obrazky(ctx, limit)
        MediaDruh.VIDEA -> Uloziste.videa(ctx, limit)
    }
    val vse by produceState(Uloziste.pamet[o.druh.name], obnova, Zmeny.verze) {
        // Nejdřív pár nejnovějších, ať je hned na co koukat, pak všechno.
        if (value == null) value = withContext(Dispatchers.IO) { nacti(200) }.ifEmpty { null }
        value = withContext(Dispatchers.IO) { nacti(0).also { Uloziste.pamet[o.druh.name] = it } }
    }
    val data = remember(vse) { if (o.slozka == null) vse else vse?.filter { it.soubor.parentFile == o.slozka } }
    val alba = o.slozka == null && Nastaveni.alba
    val vybrane = o.vybrane
    val nabidka = remember { mutableStateOf(false) }
    BackHandler(vybrane.isNotEmpty()) { vybrane.clear() }
    fun prepni(f: File) { if (f in vybrane) vybrane.remove(f) else vybrane.add(f) }

    Scaffold(topBar = {
        if (vybrane.isNotEmpty()) VyberLista(vybrane.size, { vybrane.clear() }, { vybrane.clear(); data?.let { d -> vybrane.addAll(d.map { it.soubor }) } }, {
            val z = data.orEmpty().map { it.soubor }.filter { it !in vybrane }; vybrane.clear(); vybrane.addAll(z)
        }, data?.let { d -> popisVyberu(0, d.filter { it.soubor in vybrane }.sumOf { it.velikost }) })
        else Column {
            Lista(o.titulek, data?.let { polozek(it.size) }) {
                o.slozka?.let { s ->
                    Hvezdicka(s.absolutePath)
                    IconButton(onClick = { Cesta(s.absolutePath).otevrit(posledniData.svazky) }) { Icon(Icons.Filled.FolderOpen, "Otevřít ve složkách") }
                }
            }
            if (o.slozka == null) Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!alba, { Nastaveni.alba = false }, label = { Text("Podle dní") })
                FilterChip(alba, { Nastaveni.alba = true }, label = { Text("Složky") })
            }
        }
    }, bottomBar = {
        if (vybrane.isNotEmpty()) AkceLista(vybrane.toList(), { vybrane.clear(); obnova++ }, prejmenovat = true, nabidka = nabidka)
    }) { pad ->
        val d = data
        when {
            d == null -> Nacitani(pad)
            d.isEmpty() -> Prazdne(pad, "Nic tu není")
            alba && vybrane.isEmpty() -> Alba(d, o, pad)
            else -> {
                val skupiny = remember(d) { d.groupBy { denKlic(it.pridano) } }
                val vsechny = remember(d) { d.map { it.soubor } }
                val podleCesty = remember(d) { vsechny.associateBy { it.absolutePath as Any } }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(100.dp),
                    modifier = Modifier.padding(pad).fillMaxSize().vyberTahem(o.stav, remember(d) { vsechny.map { it.absolutePath } }, { podleCesty[it] }, vybrane, 2.dp) { nabidka.value = true },
                    state = o.stav,
                    contentPadding = PaddingValues(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    skupiny.forEach { (den, polozky) ->
                        item(key = "den-$den", span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                denText(polozky[0].pridano),
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.padding(start = 8.dp, top = 14.dp, bottom = 6.dp)
                            )
                        }
                        items(polozky, key = { it.soubor.absolutePath }) { m ->
                            MediaBunka(
                                f = m.soubor, razitko = m.pridano + m.velikost,
                                video = druhJmena(m.nazev) == Druh.VIDEO,
                                vybrano = m.soubor in vybrane, rezim = vybrane.isNotEmpty(),
                                klik = {
                                    if (vybrane.isNotEmpty()) prepni(m.soubor)
                                    else Nav.jdi(Obr.Prohlizec(vsechny, vsechny.indexOf(m.soubor)))
                                },
                                dlouze = { prepni(m.soubor) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Alba(d: List<MSoubor>, o: Obr.Media, pad: PaddingValues) {
    // Data jsou od nejnovějších, takže první je složka, kam naposledy něco přibylo.
    val alba = remember(d) { d.groupBy { it.soubor.parentFile }.entries.filter { it.key != null }.toList() }
    LazyVerticalGrid(
        GridCells.Adaptive(150.dp), Modifier.padding(pad).fillMaxSize(), state = o.stavAlb, contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        items(alba, key = { it.key!!.path }) { (dir, polozky) ->
            val nazev = nazevAlba(dir!!)
            Column(Modifier.clip(RoundedCornerShape(20.dp)).clickable(role = Role.Button) { Nav.jdi(Obr.Media(nazev, o.druh, dir)) }) {
                val m = polozky[0]
                FotoNahled(m.soubor, m.pridano + m.velikost, null, Modifier.fillMaxWidth().aspectRatio(1.1f).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceVariant))
                Text(nazev, Modifier.padding(start = 6.dp, top = 6.dp, end = 6.dp), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    (if (naKarte(dir)) "SD karta • " else "") + polozky.size, Modifier.padding(start = 6.dp, end = 6.dp, bottom = 6.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun naKarte(d: File) = posledniData.svazky.any { it.vymenny && (d.path == it.cesta.path || d.path.startsWith(it.cesta.path + "/")) }

private fun nazevAlba(d: File) = when (d.name) {
    "Camera" -> "Fotoaparát"
    "Screenshots" -> "Snímky obrazovky"
    "ScreenRecorder", "Screen recordings" -> "Nahrávky obrazovky"
    "Download" -> "Stažené"
    "WhatsApp Images" -> "WhatsApp – fotky"
    "WhatsApp Video" -> "WhatsApp – videa"
    else -> d.name.ifEmpty { "Úložiště" }
}

@Composable
fun MediaBunka(f: File, razitko: Long, video: Boolean, vybrano: Boolean, rezim: Boolean, klik: () -> Unit, dlouze: () -> Unit) {
    Box(
        Modifier.aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = klik).semantics { selected = vybrano; onLongClick("Vybrat") { dlouze(); true } }
    ) {
        FotoNahled(f, razitko, f.name, Modifier.fillMaxSize())
        if (video) Icon(
            Icons.Filled.PlayCircle, null, tint = Color.White,
            modifier = Modifier.align(Alignment.BottomStart).padding(4.dp).size(22.dp)
        )
        if (rezim && !vybrano) Icon(
            Icons.Filled.RadioButtonUnchecked, null, tint = Color.White, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(26.dp)
        )
        if (vybrano) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
            Icon(
                Icons.Filled.CheckCircle, null, tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(26.dp)
            )
        }
    }
}
