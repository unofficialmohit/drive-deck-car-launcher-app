package com.drivedeck.plugin.castscreen.setup.adb

import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Cast Screen's ADB identity: one RSA-2048 key, used for classic ADB auth (TCP), for
 * Wireless debugging pairing (sent as the ADB public key) and as the TLS client
 * certificate's key afterwards (adbd matches the certificate's key to the paired one).
 */
internal class AdbKey private constructor(
    val privateKey: PrivateKey,
    val publicKey: RSAPublicKey,
    val certificate: X509Certificate,
) {
    /** The public key in ADB's own format: base64(RSAPublicKey struct) + " name" (no NUL). */
    fun adbPublicKey(): String =
        Base64.encodeToString(androidPubKey(publicKey), Base64.NO_WRAP) + " " + NAME

    /** AUTH(SIGNATURE): PKCS#1 v1.5 over the 20-byte token, as if it were a SHA-1 digest. */
    fun sign(token: ByteArray): ByteArray {
        val s = Signature.getInstance("NONEwithRSA")
        s.initSign(privateKey)
        s.update(SHA1_DIGEST_INFO)
        s.update(token)
        return s.sign()
    }

    companion object {
        const val NAME = "DriveDeck@CastScreen"

        private val SHA1_DIGEST_INFO = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14,
        )

        @Synchronized
        fun load(dir: File): AdbKey {
            dir.mkdirs()
            val priv = File(dir, "adbkey.pk8")
            val pub = File(dir, "adbkey.pub.der")
            val cert = File(dir, "adbkey.crt")
            runCatching {
                if (priv.exists() && pub.exists() && cert.exists()) {
                    val kf = KeyFactory.getInstance("RSA")
                    val pk = kf.generatePrivate(PKCS8EncodedKeySpec(priv.readBytes()))
                    val pu = kf.generatePublic(X509EncodedKeySpec(pub.readBytes())) as RSAPublicKey
                    val c = CertificateFactory.getInstance("X.509").generateCertificate(cert.inputStream()) as X509Certificate
                    return AdbKey(pk, pu, c)
                }
            }
            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(2048)
            val kp = kpg.generateKeyPair()
            val pu = kp.public as RSAPublicKey
            val der = selfSignedCert(kp.private, pu)
            val c = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
            priv.writeBytes(kp.private.encoded)
            pub.writeBytes(pu.encoded)
            cert.writeBytes(der)
            return AdbKey(kp.private, pu, c)
        }

        /** android_pubkey_encode(): modulus words, n0inv, modulus LE, R^2 mod n LE, exponent. */
        fun androidPubKey(k: RSAPublicKey): ByteArray {
            val words = 64 // 2048 bits
            val n = k.modulus
            val r32 = BigInteger.ONE.shiftLeft(32)
            val n0inv = n.mod(r32).modInverse(r32).negate().mod(r32).toLong()
            val rr = BigInteger.ONE.shiftLeft(4096).mod(n)
            val out = ByteArray(4 + 4 + 256 + 256 + 4)
            putLe32(out, 0, words.toLong())
            putLe32(out, 4, n0inv)
            le(n, 256).copyInto(out, 8)
            le(rr, 256).copyInto(out, 264)
            putLe32(out, 520, k.publicExponent.toLong())
            return out
        }

        private fun putLe32(b: ByteArray, off: Int, v: Long) {
            for (i in 0 until 4) b[off + i] = (v ushr (8 * i)).toByte()
        }

        private fun le(v: BigInteger, len: Int): ByteArray {
            val be = v.toByteArray()
            val out = ByteArray(len)
            for (i in 0 until len) {
                val j = be.size - 1 - i
                if (j >= 0) out[i] = be[j]
            }
            return out
        }

        // ---------------------------------------------------------- minimal X.509 (DER)

        private fun selfSignedCert(priv: PrivateKey, pub: RSAPublicKey): ByteArray {
            val sha256WithRsa = seq(oid("1.2.840.113549.1.1.11"), byteArrayOf(0x05, 0x00))
            val name = seq(set(seq(oid("2.5.4.3"), tlv(0x0c, "DriveDeck Cast Screen".toByteArray()))))
            val now = System.currentTimeMillis()
            val validity = seq(time(Date(now - 86_400_000L)), time(Date(now + 30L * 365 * 86_400_000L)))
            val tbs = seq(
                tlv(0xa0, int(BigInteger.valueOf(2))), // v3
                int(BigInteger(63, java.security.SecureRandom()).add(BigInteger.ONE)),
                sha256WithRsa,
                name,
                validity,
                name,
                pub.encoded, // SubjectPublicKeyInfo, already DER
            )
            val sig = Signature.getInstance("SHA256withRSA").run { initSign(priv); update(tbs); sign() }
            return seq(tbs, sha256WithRsa, tlv(0x03, byteArrayOf(0) + sig))
        }

        private fun time(d: Date): ByteArray {
            val f = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            return tlv(0x17, f.format(d).toByteArray())
        }

        private fun int(v: BigInteger) = tlv(0x02, v.toByteArray())
        private fun seq(vararg parts: ByteArray) = tlv(0x30, cat(*parts))
        private fun set(vararg parts: ByteArray) = tlv(0x31, cat(*parts))

        private fun oid(dotted: String): ByteArray {
            val p = dotted.split('.').map { it.toLong() }
            val out = ByteArrayOutputStream()
            out.write((p[0] * 40 + p[1]).toInt())
            for (v in p.drop(2)) {
                val stack = ArrayList<Int>()
                var x = v
                stack += (x and 0x7f).toInt()
                x = x shr 7
                while (x > 0) { stack += ((x and 0x7f) or 0x80).toInt(); x = x shr 7 }
                for (b in stack.reversed()) out.write(b)
            }
            return tlv(0x06, out.toByteArray())
        }

        private fun tlv(tag: Int, value: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(tag)
            val n = value.size
            when {
                n < 0x80 -> out.write(n)
                n < 0x100 -> { out.write(0x81); out.write(n) }
                n < 0x10000 -> { out.write(0x82); out.write(n shr 8); out.write(n and 0xff) }
                else -> { out.write(0x83); out.write(n shr 16); out.write((n shr 8) and 0xff); out.write(n and 0xff) }
            }
            out.write(value)
            return out.toByteArray()
        }

        private fun cat(vararg parts: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            parts.forEach { out.write(it) }
            return out.toByteArray()
        }
    }
}
