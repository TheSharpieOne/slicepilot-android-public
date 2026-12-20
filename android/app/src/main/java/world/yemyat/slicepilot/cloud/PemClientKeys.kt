package world.yemyat.slicepilot.cloud

import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.net.ssl.KeyManagerFactory

/**
 * Client certificate + private key in PEM (as Anycubic LAN Mode hands out `devicecrt` / `devicepk`)
 * -> a [KeyManagerFactory] for mutual TLS.
 *
 * Accepts PKCS#8 (`BEGIN PRIVATE KEY`), PKCS#1 (`BEGIN RSA PRIVATE KEY`) and SEC1
 * (`BEGIN EC PRIVATE KEY`). The last two are wrapped into PKCS#8 with the algorithm identifier
 * taken from the certificate's own public key, so the curve / key type always matches the cert.
 */
object PemClientKeys {
    private val PASSWORD = "slicepilot".toCharArray()

    class PemException(message: String) : Exception(message)

    internal fun pemBlocks(pem: String): List<Pair<String, ByteArray>> {
        val re = Regex("-----BEGIN ([A-Z0-9 ]+)-----([\\s\\S]*?)-----END \\1-----")
        return re.findAll(pem.replace("\\n", "\n")).map { m ->
            m.groupValues[1] to Base64.getMimeDecoder().decode(m.groupValues[2].trim())
        }.toList()
    }

    fun certificate(certPem: String): X509Certificate {
        val der = pemBlocks(certPem).firstOrNull { it.first == "CERTIFICATE" }?.second
            ?: throw PemException("no CERTIFICATE block")
        return CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
    }

    fun privateKey(keyPem: String, publicKey: PublicKey): PrivateKey {
        val (label, der) = pemBlocks(keyPem).firstOrNull { it.first.endsWith("PRIVATE KEY") }
            ?: throw PemException("no PRIVATE KEY block")
        val algorithm = publicKey.algorithm // "RSA" or "EC"
        val pkcs8 = when (label) {
            "PRIVATE KEY" -> der
            "RSA PRIVATE KEY", "EC PRIVATE KEY" -> wrapPkcs8(der, algorithmIdentifier(publicKey))
            else -> throw PemException("unsupported key block '$label'")
        }
        return KeyFactory.getInstance(algorithm).generatePrivate(PKCS8EncodedKeySpec(pkcs8))
    }

    fun keyManagerFactory(certPem: String, keyPem: String): KeyManagerFactory {
        val cert = certificate(certPem)
        val key = privateKey(keyPem, cert.publicKey)
        val ks = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("client", key, PASSWORD, arrayOf(cert))
        }
        return KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, PASSWORD) }
    }

    /** First element of the public key's SubjectPublicKeyInfo: `SEQUENCE { OID alg, params }`, as raw TLV. */
    internal fun algorithmIdentifier(publicKey: PublicKey): ByteArray {
        val spki = publicKey.encoded
        val outer = readTlv(spki, 0)
        val first = readTlv(spki, outer.contentStart)
        return spki.copyOfRange(first.start, first.end)
    }

    /** `PrivateKeyInfo ::= SEQUENCE { INTEGER 0, AlgorithmIdentifier, OCTET STRING key }`. */
    internal fun wrapPkcs8(rawKey: ByteArray, algId: ByteArray): ByteArray =
        tlv(0x30, byteArrayOf(0x02, 0x01, 0x00) + algId + tlv(0x04, rawKey))

    internal class Tlv(val start: Int, val contentStart: Int, val end: Int)

    internal fun readTlv(buf: ByteArray, at: Int): Tlv {
        if (at + 2 > buf.size) throw PemException("truncated DER")
        var i = at + 1
        val first = buf[i++].toInt() and 0xFF
        val len = if (first < 0x80) {
            first
        } else {
            val n = first and 0x7F
            if (n == 0 || n > 4 || i + n > buf.size) throw PemException("bad DER length")
            var v = 0
            repeat(n) { v = (v shl 8) or (buf[i++].toInt() and 0xFF) }
            v
        }
        if (len < 0 || i + len > buf.size) throw PemException("DER length overruns buffer")
        return Tlv(at, i, i + len)
    }

    internal fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val n = content.size
        when {
            n < 0x80 -> out.write(n)
            n < 0x100 -> { out.write(0x81); out.write(n) }
            n < 0x10000 -> { out.write(0x82); out.write(n shr 8); out.write(n and 0xFF) }
            else -> { out.write(0x83); out.write(n shr 16); out.write((n shr 8) and 0xFF); out.write(n and 0xFF) }
        }
        out.write(content)
        return out.toByteArray()
    }
}
