package com.profilemanager

import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.security.SecureRandom

/**
 * Cryptographic building blocks for the offline transfer session.
 *
 * The transport must authenticate BOTH device identities against the locally
 * trusted public keys before accepting a derived session key. Never send file
 * bytes before that authenticated handshake has completed.
 */
object ProTransferCrypto {
    private const val CURVE = "secp256r1"
    private const val AES_GCM = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128
    private val random = SecureRandom()

    data class SealedMessage(val nonce: ByteArray, val ciphertext: ByteArray)

    fun newEphemeralKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec(CURVE), random)
        }.generateKeyPair()

    fun decodeEcPublicKey(encoded: ByteArray): PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(encoded))

    /**
     * ECDH + HKDF-SHA256. The caller supplies a fresh, transcript-bound salt
     * from the authenticated handshake; the returned key is AES-256.
     */
    fun deriveSessionKey(
        localEphemeralPrivateKey: java.security.PrivateKey,
        remoteEphemeralPublicKey: PublicKey,
        transcriptSalt: ByteArray
    ): SecretKey {
        require(transcriptSalt.size >= 16) { "Handshake salt must contain at least 16 bytes" }
        val agreement = KeyAgreement.getInstance("ECDH")
        agreement.init(localEphemeralPrivateKey)
        agreement.doPhase(remoteEphemeralPublicKey, true)
        val sharedSecret = agreement.generateSecret()
        return try {
            val prk = hmac(transcriptSalt, sharedSecret)
            val info = "ProTransfer/v1/AES-256-GCM".toByteArray(Charsets.UTF_8)
            val block = hmac(prk, info + byteArrayOf(1))
            SecretKeySpec(block.copyOf(32), "AES")
        } finally {
            sharedSecret.fill(0)
        }
    }

    fun signTranscript(transcript: ByteArray, identityPrivateKey: java.security.PrivateKey): ByteArray =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(identityPrivateKey, random)
            update(transcript)
            sign()
        }

    fun verifyTranscript(
        transcript: ByteArray,
        signature: ByteArray,
        trustedIdentityPublicKey: PublicKey
    ): Boolean = runCatching {
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(trustedIdentityPublicKey)
            update(transcript)
            verify(signature)
        }
    }.getOrDefault(false)

    fun seal(plaintext: ByteArray, key: SecretKey, associatedData: ByteArray): SealedMessage {
        val nonce = ByteArray(12).also(random::nextBytes)
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(associatedData)
        return SealedMessage(nonce, cipher.doFinal(plaintext))
    }

    /** Authentication failure throws; callers must abort the transfer session. */
    fun open(message: SealedMessage, key: SecretKey, associatedData: ByteArray): ByteArray {
        require(message.nonce.size == 12) { "Invalid AES-GCM nonce" }
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, message.nonce))
        cipher.updateAAD(associatedData)
        return cipher.doFinal(message.ciphertext)
    }

    fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }
}
