@file:OptIn(ExperimentalFoundationApi::class)

package cz.sperlich.soubory.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.sperlich.soubory.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/** Uložená cesta: buď složka v telefonu ("/storage/…"), nebo na NAS ("nas:<id připojení>:/cesta"). */
class Cesta(val klic: String) {
    private val casti = if (klic.startsWith("nas:")) klic.split(":", limit = 3) else null
    val pripojeni: Pripojeni? get() = casti?.let { PripojeniUloziste.najdi(it[1]) }
    val jeNas get() = casti != null
    val cesta: String get() = casti?.getOrNull(2) ?: klic
    val nazev: String get() = cesta.trimEnd('/').substringAfterLast('/').ifEmpty { "/" }

    fun popis(svazky: List<Svazek>): String {
        val rodic = cesta.trimEnd('/').substringBeforeLast('/', "")
        if (jeNas) return (pripojeni?.nazev ?: "Připojení už neexistuje") + " › " + rodic.trim('/').replace("/", " › ").ifEmpty { "/" }
        val sv = svazek(svazky) ?: return rodic
        val zbytek = rodic.removePrefix(sv.cesta.path).trim('/')
        return if (zbytek.isEmpty()) sv.nazev else sv.nazev + " › " + zbytek.replace("/", " › ")
    }

    private fun svazek(s: List<Svazek>) = s.firstOrNull { cesta == it.cesta.path || cesta.startsWith(it.cesta.path + "/") }

    /** false = složka ani připojení už neexistuje. */
    fun existuje(): Boolean = if (jeNas) pripojeni != null else File(cesta).isDirectory

    fun otevrit(svazky: List<Svazek>) {
        if (jeNas) {
            val p = pripojeni ?: return Oznameni.ukaz("Tohle připojení k NAS už neexistuje")
            Nav.jdi(Obr.Nas(p).also { it.dir = cesta })
            return
        }
        val f = File(cesta)
        if (!f.isDirectory) return Oznameni.ukaz("Složka „$nazev“ už neexistuje, nebo není připojená karta")
        if (File(f, Zamek.SLOZKA).isDirectory) return Nav.jdi(Obr.Zamek(Misto.Lok(f)))
        val sv = svazek(svazky)
        Nav.jdi(if (sv != null) Obr.Slozka(sv.cesta, sv.nazev, f) else Obr.Slozka(f, f.name))
    }

    companion object {
        fun nas(id: String, cesta: String) = "nas:$id:$cesta"
    }
}

/** Zapíše složku do posledních cest, když se v ní uživatel aspoň chvilku zdrží (ne při pouhém procházení skrz). */
@Composable
fun ZapisCestu(klic: String?) {
    LaunchedEffect(klic) {
        if (klic != null) { delay(1000); Nastaveni.navstiveno(klic) }
    }
}

/** Přepínač oblíbené složky do horní lišty. */
@Composable
fun Hvezdicka(klic: String) {
    val ma = klic in Nastaveni.oblibene
    IconButton(onClick = {
        Nastaveni.prepniOblibene(klic)
        Oznameni.ukaz(if (ma) "Odebráno z oblíbených" else "Uloženo do oblíbených")
    }) {
        Icon(
            if (ma) Icons.Filled.Star else Icons.Outlined.StarBorder, if (ma) "Odebrat z oblíbených" else "Přidat do oblíbených",
            tint = if (ma) MaterialTheme.colorScheme.tertiary else LocalContentColor.current
        )
    }
}

object Menu {
    var zalozka by mutableIntStateOf(0)
    var otevrene by mutableStateOf(false)
        private set

    fun otevrit(z: Int = zalozka) { zalozka = z; otevrene = true }
    fun zavrit() { otevrene = false }
}

/** Vysouvací menu zleva: úložiště, oblíbené, poslední cesty. Zavřené se vůbec nevykresluje, takže nemůže nic překrýt. */
@Composable
fun BocniMenu(o: Obr, obsah: @Composable () -> Unit) {
    // Jinde by tažení do strany kolidovalo s listováním fotkami a panely.
    val tahem = o is Obr.Domu || o is Obr.Slozka || o is Obr.Nas
    Box(
        Modifier.fillMaxSize().then(if (!tahem) Modifier else Modifier.pointerInput(Unit) {
            var odKraje = false
            var posun = 0f
            detectHorizontalDragGestures(onDragStart = { odKraje = it.x < 48.dp.toPx(); posun = 0f }) { _, dx ->
                posun += dx
                if (odKraje && posun > 40.dp.toPx()) { odKraje = false; Menu.otevrit() }
            }
        })
    ) {
        obsah()
        AnimatedVisibility(Menu.otevrene, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .4f)).clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Zavřít menu") { Menu.zavrit() })
        }
        AnimatedVisibility(Menu.otevrene, enter = slideInHorizontally { -it }, exit = slideOutHorizontally { -it }) {
            Surface(
                Modifier.fillMaxHeight().fillMaxWidth(.84f).widthIn(max = 360.dp).pointerInput(Unit) {
                    var posun = 0f
                    detectHorizontalDragGestures(onDragStart = { posun = 0f }) { _, dx -> posun += dx; if (posun < -40.dp.toPx()) Menu.zavrit() }
                },
                shape = RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow
            ) {
                Column(Modifier.windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))) { ObsahMenu(o) { Menu.zavrit() } }
            }
        }
        BackHandler(Menu.otevrene) { Menu.zavrit() }
    }
}

@Composable
private fun ObsahMenu(o: Obr, zavri: () -> Unit) {
    val svazky = posledniData.svazky
    TabRow(Menu.zalozka, containerColor = Color.Transparent) {
        listOf(Icons.Filled.Folder to "Úložiště", Icons.Filled.Star to "Oblíbené", Icons.Filled.History to "Poslední cesty").forEachIndexed { i, (ikona, popis) ->
            Tab(Menu.zalozka == i, { Menu.zalozka = i }, icon = { Icon(ikona, popis) }, unselectedContentColor = MaterialTheme.colorScheme.outline)
        }
    }
    when (Menu.zalozka) {
        0 -> SeznamUlozist(svazky, zavri)
        1 -> Column {
            val tady = when (o) {
                is Obr.Slozka -> o.dir.absolutePath.takeIf { o.dir != o.koren }
                is Obr.Nas -> o.dir?.takeIf { it != "/" }?.let { Cesta.nas(o.p.id, it) }
                else -> null
            }
            Hlavicka("Oblíbené")
            if (tady != null && tady !in Nastaveni.oblibene) FilledTonalButton(
                onClick = { Nastaveni.prepniOblibene(tady) }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Icon(Icons.Filled.Star, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Uložit „${Cesta(tady).nazev}“", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Cesty(Nastaveni.oblibene, svazky, zavri, "Zatím nic. Otevři složku a klepni nahoře na hvězdičku.")
        }
        else -> Column {
            Hlavicka("Poslední cesty", if (Nastaveni.posledni.isEmpty()) null else "Vymazat") { Nastaveni.zapomenPosledni() }
            Cesty(Nastaveni.posledni, svazky, zavri, "Tady budou složky, které projdeš, v telefonu i na NAS.")
        }
    }
}

@Composable
private fun Hlavicka(text: String, akce: String? = null, klik: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (akce != null) TextButton(onClick = klik) { Text(akce) }
    }
}

@Composable
private fun Cesty(sez: List<String>, svazky: List<Svazek>, zavri: () -> Unit, prazdne: String) {
    if (sez.isEmpty()) {
        Text(prazdne, Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val chybi by produceState(emptySet<String>(), sez, Zmeny.verze) {
        value = withContext(Dispatchers.IO) { sez.filterTo(HashSet()) { !Cesta(it).existuje() } }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        items(sez, key = { it }) { k ->
            val c = Cesta(k)
            val barva = if (k in chybi) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface
            Row(
                Modifier.fillMaxWidth().animateItem().clickable(role = Role.Button) { zavri(); c.otevrit(svazky) }.padding(start = 20.dp, top = 6.dp, bottom = 6.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(if (c.jeNas) Icons.Filled.Dns else Icons.Filled.Folder, null, tint = if (c.jeNas) MaterialTheme.colorScheme.primary else barvaDruhu(Druh.SLOZKA))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(c.nazev, color = barva, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (k in chybi) "Teď není dostupná" else c.popis(svazky), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                Hvezdicka(k)
            }
        }
    }
}

@Composable
private fun SeznamUlozist(svazky: List<Svazek>, zavri: () -> Unit) {
    fun jdi(o: Obr) { zavri(); Nav.jdi(o) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
        item { PolozkaMenu(Icons.Filled.Home, MaterialTheme.colorScheme.primary, "Domů") { zavri(); while (Nav.zasobnik.size > 1) Nav.zasobnik.removeAt(Nav.zasobnik.lastIndex) } }
        items(svazky, key = { it.cesta.path }) { s ->
            val podil = (s.celkem - s.volno).toFloat() / s.celkem.coerceAtLeast(1)
            PolozkaMenu(if (s.vymenny) Icons.Filled.SdCard else Icons.Filled.Smartphone, MaterialTheme.colorScheme.primary, s.nazev, "${(podil * 100).toInt()} %", podil) {
                jdi(Obr.Slozka(s.cesta, s.nazev))
            }
        }
        item {
            PolozkaMenu(Icons.Filled.Download, barvaDruhu(Druh.SLOZKA), "Stažené") { jdi(Obr.Slozka(Uloziste.stazene(), "Stažené")) }
            PolozkaMenu(Icons.Filled.Delete, Color(0xFF1E88E5), "Koš", posledniData.kos?.takeIf { it > 0 }?.let { velikost(it) } ?: "") { jdi(Obr.Kos) }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
        }
        items(PripojeniUloziste.seznam, key = { "nas" + it.id }) { p -> PolozkaMenu(Icons.Filled.Dns, MaterialTheme.colorScheme.primary, p.nazev) { jdi(Obr.Nas(p)) } }
        item {
            PolozkaMenu(Icons.Filled.Tune, MaterialTheme.colorScheme.primary, if (PripojeniUloziste.seznam.isEmpty()) "Připojit NAS" else "Spravovat připojení") { jdi(Obr.NasSeznam) }
            PolozkaMenu(if (Trezor.odemceno) Icons.Filled.LockOpen else Icons.Filled.Lock, MaterialTheme.colorScheme.primary, "Trezor") { jdi(Obr.Trezor) }
            PolozkaMenu(Icons.Filled.Backup, MaterialTheme.colorScheme.primary, "Zálohy") { jdi(Obr.Zalohy) }
            PolozkaMenu(Icons.Filled.Settings, MaterialTheme.colorScheme.onSurfaceVariant, "Nastavení a aktualizace") { jdi(Obr.Moznosti) }
        }
    }
}

@Composable
private fun PolozkaMenu(ikona: ImageVector, barva: Color, nazev: String, vpravo: String = "", podil: Float? = null, klik: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = klik).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(ikona, null, tint = barva)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row {
                Text(nazev, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(vpravo, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (podil != null) LinearProgressIndicator(
                progress = { podil }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(5.dp).clip(CircleShape), drawStopIndicator = {}
            )
        }
    }
}
