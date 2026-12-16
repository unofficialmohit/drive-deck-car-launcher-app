package com.drivedeck.plugin.castscreen.setup.adb

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * SPAKE2 over Ed25519, byte-compatible with BoringSSL's SPAKE2_* (crypto/curve25519/spake25519.c),
 * which adbd uses for Wireless debugging pairing. Not constant-time: it only ever runs on this
 * unit against its own adbd, with a one-time code.
 */
internal class Spake2(private val alice: Boolean, private val myName: ByteArray, private val theirName: ByteArray) {
    private var privateKey = BigInteger.ZERO
    private var passwordScalar = BigInteger.ZERO
    private var passwordHash = ByteArray(0)
    private var myMsg = ByteArray(0)

    /** SPAKE2_generate_msg: 32 bytes to send. */
    fun generateMsg(password: ByteArray): ByteArray {
        val tmp = ByteArray(64).also { SecureRandom().nextBytes(it) }
        // x25519_sc_reduce, then multiply by the cofactor (as a plain 256-bit number).
        privateKey = le(tmp).mod(L).shiftLeft(3)
        val p = Point.B.mul(privateKey)

        passwordHash = MessageDigest.getInstance("SHA-512").digest(password)
        var ps = le(passwordHash).mod(L)
        // BoringSSL's fix for the missing cofactor multiplication: add multiples of l until
        // the scalar is a multiple of 8 (same value mod l). M and N aren't in the prime-order
        // subgroup, so this changes the mask point and must be reproduced exactly.
        if (ps.testBit(0)) ps = ps.add(L)
        if (ps.testBit(1)) ps = ps.add(L.shiftLeft(1))
        if (ps.testBit(2)) ps = ps.add(L.shiftLeft(2))
        passwordScalar = ps

        val mask = (if (alice) Point.M else Point.N).mul(ps)
        myMsg = p.add(mask).encode()
        return myMsg.copyOf()
    }

    /** SPAKE2_process_msg: the 64-byte shared key, or an exception if [theirMsg] is invalid. */
    fun processMsg(theirMsg: ByteArray): ByteArray {
        require(theirMsg.size == 32) { "bad SPAKE2 message" }
        val qStar = Point.decode(theirMsg) ?: throw IllegalArgumentException("bad SPAKE2 point")
        val peersMask = (if (alice) Point.N else Point.M).mul(passwordScalar)
        val qExt = qStar.add(peersMask.negate())
        val dh = qExt.mul(privateKey).encode()

        val sha = MessageDigest.getInstance("SHA-512")
        if (alice) {
            prefixed(sha, myName); prefixed(sha, theirName); prefixed(sha, myMsg); prefixed(sha, theirMsg)
        } else {
            prefixed(sha, theirName); prefixed(sha, myName); prefixed(sha, theirMsg); prefixed(sha, myMsg)
        }
        prefixed(sha, dh)
        prefixed(sha, passwordHash)
        return sha.digest()
    }

    private fun prefixed(sha: MessageDigest, data: ByteArray) {
        val len = ByteArray(8)
        var n = data.size.toLong()
        for (i in 0 until 8) { len[i] = (n and 0xff).toByte(); n = n ushr 8 }
        sha.update(len)
        sha.update(data)
    }

    /** Ed25519 point in extended coordinates (X:Y:Z:T), x = X/Z, y = Y/Z, xy = T/Z. */
    class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger) {
        fun add(o: Point): Point {
            val a = y.subtract(x).multiply(o.y.subtract(o.x)).mod(P)
            val b = y.add(x).multiply(o.y.add(o.x)).mod(P)
            val c = t.multiply(D2).multiply(o.t).mod(P)
            val d = z.shiftLeft(1).multiply(o.z).mod(P)
            val e = b.subtract(a)
            val f = d.subtract(c)
            val g = d.add(c)
            val h = b.add(a)
            return Point(e.multiply(f).mod(P), g.multiply(h).mod(P), f.multiply(g).mod(P), e.multiply(h).mod(P))
        }

        fun negate() = Point(P.subtract(x).mod(P), y, z, P.subtract(t).mod(P))

        fun mul(k: BigInteger): Point {
            var r = IDENTITY
            for (i in k.bitLength() - 1 downTo 0) {
                r = r.add(r)
                if (k.testBit(i)) r = r.add(this)
            }
            return r
        }

        fun encode(): ByteArray {
            val zi = z.modInverse(P)
            val ax = x.multiply(zi).mod(P)
            val ay = y.multiply(zi).mod(P)
            val out = ByteArray(32)
            val be = ay.toByteArray()
            for (i in 0 until 32) {
                val j = be.size - 1 - i
                if (j >= 0) out[i] = be[j]
            }
            if (ax.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
            return out
        }

        companion object {
            val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
            private val Dc: BigInteger = BigInteger.valueOf(-121665).multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P)
            val D2: BigInteger = Dc.shiftLeft(1).mod(P)
            private val SQRT_M1: BigInteger = BigInteger.valueOf(2).modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)

            val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

            fun affine(x: BigInteger, y: BigInteger) = Point(x, y, BigInteger.ONE, x.multiply(y).mod(P))

            fun decode(s: ByteArray): Point? {
                if (s.size != 32) return null
                val sign = (s[31].toInt() ushr 7) and 1
                val b = s.copyOf()
                b[31] = (b[31].toInt() and 0x7f).toByte()
                val y = le(b)
                if (y >= P) return null
                val yy = y.multiply(y).mod(P)
                val u = yy.subtract(BigInteger.ONE).mod(P)
                val v = Dc.multiply(yy).add(BigInteger.ONE).mod(P)
                val xx = u.multiply(v.modInverse(P)).mod(P)
                var x = xx.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P)
                if (x.multiply(x).subtract(xx).mod(P).signum() != 0) x = x.multiply(SQRT_M1).mod(P)
                if (x.multiply(x).subtract(xx).mod(P).signum() != 0) return null
                if (x.testBit(0) != (sign == 1)) x = P.subtract(x).mod(P)
                return affine(x, y)
            }

            private fun hex(h: String) = ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

            /** Base point: y = 4/5, x even. */
            val B: Point = decode(hex("5866666666666666666666666666666666666666666666666666666666666666"))!!
            /** BoringSSL's M and N (hash-to-point of "edwards25519 point generation seed (M)" / "(N)"). */
            val M: Point = decode(hex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e"))!!
            val N: Point = decode(hex("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778"))!!
        }
    }

    companion object {
        val L: BigInteger = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))

        /** Little-endian unsigned. */
        fun le(b: ByteArray): BigInteger {
            val be = ByteArray(b.size + 1)
            for (i in b.indices) be[b.size - i] = b[i]
            return BigInteger(be)
        }
    }
}
