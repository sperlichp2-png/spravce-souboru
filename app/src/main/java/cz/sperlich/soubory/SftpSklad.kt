package cz.sperlich.soubory

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Příkazy knihovny berou * ? [ a \\ jako zástupné znaky. Bez uvození by smazání souboru "a*" smazalo i všechno od "a". */
internal fun sftpUvod(cesta: String) = cesta.replace(Regex("""[\\*?\[]""")) { "\\" + it.value }

/** Jméno poslané serverem. Škodlivý server by přes "../" mohl zapisovat mimo cílovou složku. */
internal fun sftpJmenoOk(j: String) = j.isNotEmpty() && j != "." && j != ".." && '/' !in j && '\u0000' !in j

/**
 * Složka na NAS. Čtení a zápis mají každý své spojení, protože při šifrování běží současně.
 * Rozepsaný přenos se po výpadku nikdy nenavazuje – skončí chybou a soubor se zpracuje znovu.
 */
class SftpSklad(private val koren: String, private val pripoj: () -> ChannelSftp) : Sklad {
    private var cteni: ChannelSftp? = null
    private var zapis: ChannelSftp? = null

    private fun zije(c: ChannelSftp?) = c != null && runCatching { c.isConnected && c.session.isConnected }.getOrDefault(false)
    private fun r(): ChannelSftp = cteni?.takeIf { zije(it) } ?: pripoj().also { odpoj(cteni); cteni = it }
    private fun w(): ChannelSftp = zapis?.takeIf { zije(it) } ?: pripoj().also { odpoj(zapis); zapis = it }
    private fun odpoj(c: ChannelSftp?) {
        if (c == null) return
        runCatching { c.disconnect() }
        runCatching { c.session.disconnect() }
    }

    private fun c(cesta: String) = if (cesta.isEmpty()) koren else koren.trimEnd('/') + "/" + cesta
    private fun u(cesta: String) = sftpUvod(c(cesta))

    override fun seznam(cesta: String): List<PolSkladu> {
        val out = ArrayList<PolSkladu>()
        for (o in r().ls(u(cesta))) {
            val e = o as ChannelSftp.LsEntry
            if (e.filename == "." || e.filename == "..") continue
            if (!sftpJmenoOk(e.filename)) throw IOException("Server poslal neplatné jméno souboru")
            out += PolSkladu(e.filename, e.attrs.isDir, e.attrs.isLink, e.attrs.size, e.attrs.mTime * 1000L)
        }
        return out
    }

    override fun existuje(cesta: String): Boolean = try {
        r().lstat(u(cesta)); true
    } catch (e: SftpException) {
        if (e.id == ChannelSftp.SSH_FX_NO_SUCH_FILE) false else throw e
    }

    override fun cti(cesta: String): InputStream = r().get(u(cesta))
    override fun pis(cesta: String): OutputStream = w().put(u(cesta), ChannelSftp.OVERWRITE)

    override fun mkdir(cesta: String) {
        if (!existuje(cesta)) w().mkdir(c(cesta))
    }

    override fun mkdirNova(cesta: String): Boolean = try {
        w().mkdir(c(cesta)); true
    } catch (e: SftpException) {
        false
    }

    override fun prejmenuj(z: String, na: String) {
        // Některé servery by cíl tiše přepsaly.
        if (existuje(na)) throw IOException("Soubor $na už existuje")
        w().rename(u(z), u(na))
    }

    override fun smaz(cesta: String) = w().rm(u(cesta))
    override fun smazSlozku(cesta: String) = w().rmdir(u(cesta))
    override fun nastavCas(cesta: String, ms: Long) = w().setMtime(u(cesta), (ms / 1000).toInt())

    /** SFTP samo zápis na disk potvrdit neumí, zkusí se příkaz sync. Bez shellu vrátí false a volající čeká. */
    override fun potvrd(): Boolean = runCatching {
        val e = w().session.openChannel("exec") as ChannelExec
        try {
            e.setCommand("sync")
            e.inputStream = null
            e.connect(15000)
            val konec = System.currentTimeMillis() + 180_000
            while (!e.isClosed && System.currentTimeMillis() < konec) Thread.sleep(50)
            e.isClosed && e.exitStatus == 0
        } finally {
            e.disconnect()
        }
    }.getOrDefault(false)

    override fun zavri() {
        odpoj(cteni); odpoj(zapis)
        cteni = null; zapis = null
    }
}
