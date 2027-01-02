package cz.sperlich.soubory.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Hromadný výběr jako v Galerii a Gmailu, stejný ve všech seznamech:
 * - podržení vybere položku; když se prst hned zvedne, ukáže se nabídka
 * - podržení a tah vybere celý úsek, u okraje se seznam sám posouvá
 * - při zapnutém výběru podržení další položky vybere všechno mezi nimi
 *
 * [klice] = klíče položek v pořadí na obrazovce, [polozka] = položka podle klíče (null = nadpis a podobně).
 */
@Composable
fun <T : Any> Modifier.vyberTahem(stav: LazyListState, klice: List<Any>, polozka: (Any) -> T?, vybrane: SnapshotStateList<T>, nabidka: () -> Unit): Modifier =
    tah(stav, { p ->
        val i = stav.layoutInfo
        val y = p.y + i.viewportStartOffset
        i.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size }?.key
    }, klice, polozka, vybrane, nabidka)

@Composable
fun <T : Any> Modifier.vyberTahem(
    stav: LazyGridState, klice: List<Any>, polozka: (Any) -> T?, vybrane: SnapshotStateList<T>, okraj: Dp, nabidka: () -> Unit
): Modifier {
    val vlevo = with(LocalDensity.current) { okraj.toPx() }
    return tah(stav, { p ->
        val i = stav.layoutInfo
        val y = p.y + i.viewportStartOffset
        val x = p.x - vlevo
        i.visibleItemsInfo.firstOrNull { y >= it.offset.y && y < it.offset.y + it.size.height && x >= it.offset.x && x < it.offset.x + it.size.width }?.key
    }, klice, polozka, vybrane, nabidka)
}

@Composable
private fun <T : Any> Modifier.tah(
    stav: ScrollableState, najdi: (Offset) -> Any?, klice: List<Any>, polozka: (Any) -> T?, vybrane: SnapshotStateList<T>, nabidka: () -> Unit
): Modifier {
    val scope = rememberCoroutineScope()
    val hmat = LocalHapticFeedback.current
    val aktKlice by rememberUpdatedState(klice)
    val aktPolozka by rememberUpdatedState(polozka)
    val aktNabidka by rememberUpdatedState(nabidka)
    return pointerInput(stav, vybrane) {
        awaitEachGesture {
            val dolu = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            // Klepnutí, posun nebo druhý prst = obyčejné gesto, nechá se být.
            val jine = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                var konec = false
                while (!konec) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    val z = e.changes.firstOrNull { it.id == dolu.id }
                    konec = e.changes.size > 1 || z == null || !z.pressed || (z.position - dolu.position).getDistance() > viewConfiguration.touchSlop
                }
                true
            }
            val k = if (jine != null) null else najdi(dolu.position)
            val prvni = k?.let { aktPolozka(it) }
            if (k == null || prvni == null) return@awaitEachGesture
            hmat.performHapticFeedback(HapticFeedbackType.LongPress)

            val puvodni = vybrane.toList()
            val drzel = prvni in puvodni
            fun oznac(z: Any, na: Any) {
                val l = aktKlice
                val a = l.indexOf(z); val i = l.indexOf(na)
                if (a < 0 || i < 0) return
                val cil = LinkedHashSet(puvodni)
                for (n in if (a <= i) a..i else a downTo i) aktPolozka(l[n])?.let { cil += it }
                if (cil.size != vybrane.size || !vybrane.containsAll(cil)) { vybrane.clear(); vybrane.addAll(cil) }
            }
            // Úsek od naposledy vybrané položky.
            val kotva = if (puvodni.isEmpty() || drzel) k else aktKlice.firstOrNull { aktPolozka(it) == puvodni.last() } ?: k
            if (!drzel) oznac(kotva, k)

            var misto = dolu.position
            var tazeno = false
            var rychlost = 0f
            fun podPrstem() { najdi(misto)?.takeIf { aktPolozka(it) != null }?.let { oznac(kotva, it) } }
            val posun = scope.launch {
                while (true) {
                    if (rychlost != 0f) { stav.scrollBy(rychlost); podPrstem() }
                    delay(16)
                }
            }
            try {
                while (true) {
                    val e = awaitPointerEvent(PointerEventPass.Initial)
                    val z = e.changes.firstOrNull { it.id == dolu.id }
                    e.changes.forEach { it.consume() }
                    if (z == null || !z.pressed) break
                    misto = z.position
                    if ((misto - dolu.position).getDistance() > viewConfiguration.touchSlop) tazeno = true
                    if (tazeno) {
                        val kraj = 72.dp.toPx()
                        rychlost = when {
                            misto.y < kraj -> -(kraj - misto.y).coerceAtMost(kraj) / 4
                            misto.y > size.height - kraj -> (misto.y - (size.height - kraj)).coerceAtMost(kraj) / 4
                            else -> 0f
                        }
                        podPrstem()
                    }
                }
            } finally {
                posun.cancel()
            }
            if (!tazeno) {
                if (drzel) vybrane.remove(prvni) else if (puvodni.isEmpty()) aktNabidka()
            }
        }
    }
}

/** Nabídka po podržení jedné položky. */
@Composable
fun NabidkaDialog(nazev: String, akce: List<Akce>, zavrit: () -> Unit) {
    Dialog(onDismissRequest = zavrit) {
        Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
                Text(
                    nazev, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                akce.forEach { x ->
                    Row(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { zavrit(); x.klik() }.padding(horizontal = 24.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(x.ikona, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(20.dp))
                        Text(x.popis, style = MaterialTheme.typography.bodyLarge)
                    }
                }
                TextButton(onClick = zavrit, Modifier.align(Alignment.End).padding(end = 12.dp)) { Text("Vybrat další položky") }
            }
        }
    }
}
