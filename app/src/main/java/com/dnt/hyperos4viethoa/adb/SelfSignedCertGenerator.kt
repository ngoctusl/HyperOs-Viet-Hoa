package com.dnt.hyperos4viethoa.adb

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Pure JCA + ASN.1 DER X.509 v3 self-signed certificate generator (RFC 5280 compliant).
 * Zero BouncyCastle or sun.security dependencies — immune to Android 17 NoClassDefFoundError.
 */
object SelfSignedCertGenerator {

    // sha256WithRSAEncryption OID: 1.2.840.113549.1.1.11 + NULL
    private val SHA256_WITH_RSA_ALG_ID = derSeq(
        byteArrayOf(
            0x06, 0x09,
            0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B
        ),
        byteArrayOf(0x05, 0x00)
    )

    // commonName OID: 2.5.4.3
    private val OID_CN = byteArrayOf(0x06, 0x03, 0x55, 0x04, 0x03)

    fun generate(keyPair: KeyPair, commonName: String = "HyperOS4VietHoaDNT"): X509Certificate {
        val now = Date(System.currentTimeMillis() - 60_000L * 60L * 24L)
        val expiry = Date(System.currentTimeMillis() + 1000L * 60L * 60L * 24L * 365L * 20L)

        // [0] EXPLICIT INTEGER 2 (X.509 v3)
        val version = derTagged(0xA0, derInt(BigInteger.valueOf(2)))
        val serial = derInt(BigInteger(63, SecureRandom()).abs().add(BigInteger.ONE))
        val name = derName(commonName)
        val validity = derSeq(derTime(now), derTime(expiry))
        val spki = keyPair.public.encoded // Already DER SubjectPublicKeyInfo

        val tbsCert = derSeq(
            version,
            serial,
            SHA256_WITH_RSA_ALG_ID,
            name,
            validity,
            name,
            spki
        )

        val sig = Signature.getInstance("SHA256withRSA")
        sig.initSign(keyPair.private)
        sig.update(tbsCert)
        val sigBytes = sig.sign()

        val certDer = derSeq(
            tbsCert,
            SHA256_WITH_RSA_ALG_ID,
            derBitString(sigBytes)
        )

        val cf = CertificateFactory.getInstance("X.509")
        return cf.generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
    }

    private fun derName(cn: String): ByteArray {
        val cnUtf8 = derWrap(0x0C, cn.toByteArray(StandardCharsets.UTF_8))
        val atv = derSeq(OID_CN, cnUtf8)
        val rdn = derWrap(0x31, atv)
        return derSeq(rdn)
    }

    private fun derTime(date: Date): ByteArray {
        val utc = TimeZone.getTimeZone("UTC")
        val cal = Calendar.getInstance(utc).apply { time = date }
        val year = cal.get(Calendar.YEAR)
        return if (year in 1950..2049) {
            val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = utc }
            derWrap(0x17, fmt.format(date).toByteArray(StandardCharsets.US_ASCII)) // UTCTime
        } else {
            val fmt = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply { timeZone = utc }
            derWrap(0x18, fmt.format(date).toByteArray(StandardCharsets.US_ASCII)) // GeneralizedTime
        }
    }

    private fun derInt(value: BigInteger): ByteArray = derWrap(0x02, value.toByteArray())

    private fun derBitString(bytes: ByteArray): ByteArray {
        val body = ByteArray(bytes.size + 1)
        body[0] = 0x00
        System.arraycopy(bytes, 0, body, 1, bytes.size)
        return derWrap(0x03, body)
    }

    private fun derSeq(vararg items: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (item in items) out.write(item)
        return derWrap(0x30, out.toByteArray())
    }

    private fun derTagged(tag: Int, content: ByteArray): ByteArray = derWrap(tag, content)

    private fun derWrap(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 128 -> out.write(len)
            len < 256 -> {
                out.write(0x81)
                out.write(len)
            }
            len < 65536 -> {
                out.write(0x82)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0x83)
                out.write((len shr 16) and 0xFF)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }
}
