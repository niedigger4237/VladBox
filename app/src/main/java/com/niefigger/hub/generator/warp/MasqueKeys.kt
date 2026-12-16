package com.niefigger.hub.generator.warp

import org.bouncycastle.asn1.ASN1Encoding
import org.bouncycastle.asn1.ASN1ObjectIdentifier
import org.bouncycastle.asn1.DERBitString
import org.bouncycastle.asn1.sec.ECPrivateKey
import org.bouncycastle.asn1.sec.SECNamedCurves
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.bouncycastle.crypto.generators.ECKeyPairGenerator
import org.bouncycastle.crypto.params.ECDomainParameters
import org.bouncycastle.crypto.params.ECKeyGenerationParameters
import org.bouncycastle.crypto.params.ECPrivateKeyParameters
import org.bouncycastle.crypto.params.ECPublicKeyParameters
import org.bouncycastle.util.encoders.Base64
import java.security.SecureRandom

/** Cloudflare MASQUE key formats: SEC1 private key, SPKI public key, standard Base64. */
internal object MasqueKeys {
    private val curveOid = ASN1ObjectIdentifier("1.2.840.10045.3.1.7")
    private val curve = SECNamedCurves.getByName("secp256r1")
    private val domain = ECDomainParameters(curve.curve, curve.g, curve.n, curve.h)
    private val algorithm = AlgorithmIdentifier(X9ObjectIdentifiers.id_ecPublicKey, curveOid)

    // Not a data class: the default representation must not expose private material.
    class Material(val privateKeyDer: String, val publicKeyDer: String)

    fun generate(): Material {
        val generator = ECKeyPairGenerator().apply {
            init(ECKeyGenerationParameters(domain, SecureRandom()))
        }
        val pair = generator.generateKeyPair()
        val secret = (pair.private as ECPrivateKeyParameters).d
        val point = (pair.public as ECPublicKeyParameters).q.getEncoded(false)
        val privateDer = ECPrivateKey(256, secret, DERBitString(point), curveOid).getEncoded(ASN1Encoding.DER)
        try {
            return Material(Base64.toBase64String(privateDer),
                Base64.toBase64String(SubjectPublicKeyInfo(algorithm, point).getEncoded(ASN1Encoding.DER)))
        } finally { privateDer.fill(0) }
    }

    private fun decode(value: String): ByteArray {
        require(value.length in 4..2048 && value.matches(Regex("[A-Za-z0-9+/]+={0,2}")))
        val raw = Base64.decode(value)
        require(Base64.toBase64String(raw) == value)
        return raw
    }

    fun normalizePublicKey(value: String): String {
        try {
            require(value.length <= 4096)
            val trimmed = value.trim()
            val body = if (trimmed.startsWith("-----BEGIN PUBLIC KEY-----")) {
                require(trimmed.endsWith("-----END PUBLIC KEY-----"))
                trimmed.removePrefix("-----BEGIN PUBLIC KEY-----").removeSuffix("-----END PUBLIC KEY-----")
            } else trimmed
            val raw = decode(body.filterNot { it.isWhitespace() })
            val info = SubjectPublicKeyInfo.getInstance(raw)
            require(info.algorithm.algorithm == algorithm.algorithm &&
                info.algorithm.parameters == curveOid && info.publicKeyData.padBits == 0)
            val encodedPoint = info.publicKeyData.bytes
            require(encodedPoint.size == 65 && encodedPoint[0].toInt() == 4)
            val point = curve.curve.decodePoint(encodedPoint)
            require(!point.isInfinity && point.isValid)
            return Base64.toBase64String(SubjectPublicKeyInfo(algorithm, point.getEncoded(false)).getEncoded(ASN1Encoding.DER))
        } catch (_: Exception) {
            throw IllegalArgumentException("Invalid MASQUE P-256 public key")
        }
    }

    fun validatePrivateKey(value: String): String {
        var raw: ByteArray? = null
        try {
            val decoded = decode(value)
            raw = decoded
            val key = ECPrivateKey.getInstance(decoded)
            require(key.parametersObject == curveOid && key.key.signum() > 0 && key.key < curve.n)
            val expected = curve.g.multiply(key.key).normalize().getEncoded(false)
            require(key.publicKey != null && key.publicKey.padBits == 0 &&
                key.publicKey.bytes.contentEquals(expected))
            return value
        } catch (_: Exception) {
            throw IllegalArgumentException("Invalid MASQUE SEC1 private key")
        } finally { raw?.fill(0) }
    }
}
