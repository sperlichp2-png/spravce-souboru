package cz.sperlich.soubory

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Šifrování souborů po blocích (1 MB) pomocí AES-256-GCM.
 * Formát: "TRZ1" | nonce(8) | opakovaně [délka(4) | šifrovaný blok + tag].
 * Každý blok má vlastní IV (nonce + pořadí) a ví, jestli je poslední – takže
 * nejde nepozorovaně prohodit, vynechat ani useknout žádnou část.
 */
object Krypto {
    private const val BLOK = 1 shl 20
    /** Magic, nonce, délka, blok a jeho kontrolní součet. */
    const val PRVNI_BLOK = 4 + 8 + 4 + BLOK + 16
    private val MAGIC = "TRZ1".toByteArray()
    private val nahoda = SecureRandom()

    fun nahodne(n: Int) = ByteArray(n).also { nahoda.nextBytes(it) }

    private fun iv(nonce: ByteArray, index: Int) = ByteBuffer.allocate(12).put(nonce).putInt(index).array()
    private fun aad(index: Int, posledni: Boolean) =
        ByteBuffer.allocate(5).putInt(index).put(if (posledni) 1 else 0).array()

    private fun precti(vstup: InputStream, buf: ByteArray): Int {
        var n = 0
        while (n < buf.size) {
            val r = vstup.read(buf, n, buf.size - n)
            if (r < 0) break
            n += r
        }
        return n
    }

    fun sifrovat(vstup: InputStream, vystup: OutputStream, klic: SecretKey, pricti: (Long) -> Unit = {}) {
        val out = DataOutputStream(BufferedOutputStream(vystup, 1 shl 16))
        val nonce = nahodne(8)
        out.write(MAGIC)
        out.write(nonce)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        var a = ByteArray(BLOK)
        var b = ByteArray(BLOK)
        var na = precti(vstup, a)
        var index = 0
        while (true) {
            val nb = if (na == BLOK) precti(vstup, b) else 0
            val posledni = nb == 0
            c.init(Cipher.ENCRYPT_MODE, klic, GCMParameterSpec(128, iv(nonce, index)))
            c.updateAAD(aad(index, posledni))
            val ct = c.doFinal(a, 0, na)
            out.writeInt(ct.size)
            out.write(ct)
            pricti(na.toLong())
            if (posledni) break
            val t = a; a = b; b = t
            na = nb
            index++
        }
        out.flush()
    }

    fun desifrovat(vstup: InputStream, vystup: OutputStream, klic: SecretKey) {
        val bis = BufferedInputStream(vstup, 1 shl 16)
        val din = DataInputStream(bis)
        val m = ByteArray(4)
        din.readFully(m)
        if (!m.contentEquals(MAGIC)) throw IOException("Poškozený soubor v trezoru")
        val nonce = ByteArray(8)
        din.readFully(nonce)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        var index = 0
        while (true) {
            val delka = din.readInt()
            if (delka < 16 || delka > BLOK + 16) throw IOException("Poškozený soubor v trezoru")
            val ct = ByteArray(delka)
            din.readFully(ct)
            bis.mark(1)
            val posledni = bis.read() < 0
            bis.reset()
            c.init(Cipher.DECRYPT_MODE, klic, GCMParameterSpec(128, iv(nonce, index)))
            c.updateAAD(aad(index, posledni))
            vystup.write(c.doFinal(ct))
            if (posledni) break
            index++
        }
        vystup.flush()
    }

    fun zasifrovatBajty(data: ByteArray, klic: SecretKey): ByteArray =
        ByteArrayOutputStream().also { sifrovat(ByteArrayInputStream(data), it, klic) }.toByteArray()

    fun desifrovatBajty(data: ByteArray, klic: SecretKey): ByteArray =
        ByteArrayOutputStream().also { desifrovat(ByteArrayInputStream(data), it, klic) }.toByteArray()
}
