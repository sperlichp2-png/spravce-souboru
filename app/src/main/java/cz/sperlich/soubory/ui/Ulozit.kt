package cz.sperlich.soubory.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.sperlich.soubory.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Výběr místa pro soubory poslané z jiné aplikace. */
@Composable
fun UlozitObr() {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) {
        val s = withContext(Dispatchers.IO) { Uloziste.svazky(ctx) }
        if (s.isNotEmpty()) posledniData = posledniData.copy(svazky = s)
    }
    val svazky = posledniData.svazky
    val oblibene = Nastaveni.oblibene
    val posledni = Nastaveni.posledni.filter { it !in oblibene }.take(5)
    val slozka = barvaDruhu(Druh.SLOZKA)
    val hlavni = MaterialTheme.colorScheme.primary
    Scaffold(topBar = { Lista(if (Schranka.ukladam) "Kam uložit?" else if (Schranka.vyjmout) "Kam přesunout?" else "Kam kopírovat?", Schranka.popis) }) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                Skupina("Místo") {
                    RadekMista(Icons.Filled.Download, slozka, "Stažené", "") { Nav.jdi(Obr.Slozka(Uloziste.stazene(), "Stažené")) }
                    svazky.forEach { s ->
                        RadekMista(if (s.vymenny) Icons.Filled.SdCard else Icons.Filled.Smartphone, hlavni, s.nazev, "Volných ${velikost(s.volno)}") { Nav.jdi(Obr.Slozka(s.cesta, s.nazev)) }
                    }
                    PripojeniUloziste.seznam.forEach { p -> RadekMista(Icons.Filled.Dns, hlavni, p.nazev, "NAS") { Nav.jdi(Obr.Nas(p)) } }
                }
            }
            if (oblibene.isNotEmpty()) item {
                Skupina("Oblíbené") { oblibene.map { Cesta(it) }.forEach { c -> RadekMista(Icons.Filled.Star, MaterialTheme.colorScheme.tertiary, c.nazev, c.popis(svazky)) { c.otevrit(svazky) } } }
            }
            if (posledni.isNotEmpty()) item {
                Skupina("Poslední cesty") { posledni.map { Cesta(it) }.forEach { c -> RadekMista(Icons.Filled.History, slozka, c.nazev, c.popis(svazky)) { c.otevrit(svazky) } } }
            }
        }
    }
}

/** Připomínka na obrazovkách, kam se vkládat nedá: soubor pořád čeká a dá se pokračovat. */
@Composable
fun CekaNaVlozeni() {
    val vyber = Nav.zasobnik.last() is Obr.Ulozit
    Surface(tonalElevation = 3.dp, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (vyber) (if (Schranka.ukladam) "Otevři složku a dej Uložit sem" else if (Schranka.vyjmout) "Otevři složku a dej Přesunout sem" else "Otevři složku a dej Vložit sem") else if (Schranka.ukladam) "Ještě neuloženo" else if (Schranka.vyjmout) "Čeká na přesunutí" else "Čeká na zkopírování",
                    style = MaterialTheme.typography.labelLarge
                )
                Text(Schranka.popis, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton({ Schranka.vycistit() }) { Text("Zrušit") }
            if (!vyber) Button({ Nav.vyberMista() }) { Text("Vybrat místo") }
        }
    }
}
