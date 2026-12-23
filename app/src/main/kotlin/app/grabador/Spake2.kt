package app.grabador

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * SPAKE2 over edwards25519 exactly as BoringSSL has it (crypto/curve25519/spake25519.c, Copyright 2016 Google Inc., ISC license: THIRD_PARTY_NOTICES.md): it is what adbd's
 * wireless-debugging pairing speaks, and Android has no public API for it. Ported instead of adding a native library: Spake2Test holds it to vectors made with the C code.
 * shortcut: BigInteger is not constant time; the password is a code good for one try, over loopback. Do not use it for anything else.
 */
internal class Spake2(private val alice: Boolean, private val myName: ByteArray, private val theirName: ByteArray, password: ByteArray, seed: ByteArray = ByteArray(64).also(SecureRandom()::nextBytes)) {
    private val hash = sha512(password)
    private val secret = le(seed).mod(L).shiftLeft(3) // a multiple of the cofactor: clears any small-order part of the peer's point
    // BoringSSL's fix for its own missing shift: multiples of the order make the scalar a multiple of eight too
    private val w = (0..2).fold(le(hash).mod(L)) { s, i -> if (s.testBit(i)) s + L.shiftLeft(i) else s }

    val message: ByteArray = encode(add(mul(secret, BASE), mul(w, if (alice) M else N)))

    /** The 64-byte key both sides share when both used the same password; null when [theirs] is not a point. */
    fun key(theirs: ByteArray): ByteArray? {
        val q = decode(theirs) ?: return null
        val mask = mul(w, if (alice) N else M)
        val shared = encode(mul(secret, add(q, P.subtract(mask.first) to mask.second)))
        val ours = listOf(myName to message, theirName to theirs).let { if (alice) it else it.reversed() }
        return sha512(*(ours.map { it.first } + ours.map { it.second } + listOf(shared, hash)).flatMap { listOf(length(it.size), it) }.toTypedArray())
    }

    private companion object {
        val TWO: BigInteger = BigInteger.valueOf(2) // BigInteger.TWO needs API 33
        val P: BigInteger = TWO.pow(255) - 19.toBigInteger()
        val L: BigInteger = TWO.pow(252) + BigInteger("27742317777372353535851937790883648493")
        val D: BigInteger = (-121665).toBigInteger().multiply(121666.toBigInteger().modInverse(P)).mod(P)
        val BASE = decode(hex("5866666666666666666666666666666666666666666666666666666666666666"))!!
        val M = decode(hex("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e"))!!
        val N = decode(hex("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778"))!!

        fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        fun le(b: ByteArray) = BigInteger(1, b.reversedArray())
        fun length(n: Int) = ByteArray(8) { (n.toLong() shr (8 * it)).toByte() }
        fun sha512(vararg parts: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").run { parts.forEach(::update); digest() }

        /** The complete addition law of the curve, in affine coordinates. */
        fun add(a: Pair<BigInteger, BigInteger>, b: Pair<BigInteger, BigInteger>): Pair<BigInteger, BigInteger> {
            val xx = a.first * b.first; val yy = a.second * b.second
            val t = (D * xx.mod(P)).mod(P) * yy.mod(P)
            val plus = BigInteger.ONE + t; val minus = BigInteger.ONE - t
            val inv = (plus * minus).modInverse(P)
            return ((a.first * b.second + b.first * a.second).mod(P) * minus.mod(P) * inv).mod(P) to ((yy + xx).mod(P) * plus.mod(P) * inv).mod(P)
        }

        fun mul(k: BigInteger, p: Pair<BigInteger, BigInteger>): Pair<BigInteger, BigInteger> {
            var r = BigInteger.ZERO to BigInteger.ONE
            for (i in k.bitLength() - 1 downTo 0) { r = add(r, r); if (k.testBit(i)) r = add(r, p) }
            return r
        }

        fun encode(p: Pair<BigInteger, BigInteger>): ByteArray {
            val v = if (p.first.testBit(0)) p.second.setBit(255) else p.second
            return ByteArray(32) { v.shiftRight(8 * it).toByte() }
        }

        /** RFC 8032, 5.1.3. */
        fun decode(b: ByteArray): Pair<BigInteger, BigInteger>? {
            if (b.size != 32) return null
            val v = le(b)
            val y = v.clearBit(255).mod(P)
            val y2 = (y * y).mod(P)
            val x2 = ((y2 - BigInteger.ONE) * (D * y2 + BigInteger.ONE).modInverse(P)).mod(P)
            var x = x2.modPow((P + 3.toBigInteger()).shiftRight(3), P)
            if ((x * x - x2).mod(P).signum() != 0) x = (x * TWO.modPow((P - BigInteger.ONE).shiftRight(2), P)).mod(P)
            if ((x * x - x2).mod(P).signum() != 0) return null
            return (if (x.testBit(0) != v.testBit(255)) (P - x).mod(P) else x) to y
        }
    }
}
