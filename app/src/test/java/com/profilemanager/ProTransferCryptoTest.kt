package com.profilemanager

import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import javax.crypto.AEADBadTagException

class ProTransferCryptoTest {
    private fun ecKeyPair() = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    @Test fun bothPeersDeriveSameSessionKey() {
        val alice = ProTransferCrypto.newEphemeralKeyPair()
        val bob = ProTransferCrypto.newEphemeralKeyPair()
        val salt = ByteArray(32) { it.toByte() }
        val aliceKey = ProTransferCrypto.deriveSessionKey(alice.private, bob.public, salt)
        val bobKey = ProTransferCrypto.deriveSessionKey(bob.private, alice.public, salt)
        assertArrayEquals(aliceKey.encoded, bobKey.encoded)
        assertEquals(32, aliceKey.encoded.size)
    }

    @Test fun aesGcmRoundTripAndAuthenticatesAssociatedData() {
        val ephemeral = ProTransferCrypto.newEphemeralKeyPair()
        val peer = ProTransferCrypto.newEphemeralKeyPair()
        val key = ProTransferCrypto.deriveSessionKey(ephemeral.private, peer.public, ByteArray(32) { 7 })
        val aad = "file:photos/image.jpg:chunk:0".toByteArray()
        val plaintext = ByteArray(8192) { (it % 251).toByte() }
        val sealed = ProTransferCrypto.seal(plaintext, key, aad)
        assertArrayEquals(plaintext, ProTransferCrypto.open(sealed, key, aad))
        try {
            ProTransferCrypto.open(sealed, key, "different metadata".toByteArray())
            fail("Modified associated data must be rejected")
        } catch (_: AEADBadTagException) {
            // Expected: GCM authentication protects both payload and metadata.
        }
    }

    @Test fun transcriptSignatureRequiresTrustedIdentityKey() {
        val trusted = ecKeyPair()
        val attacker = ecKeyPair()
        val transcript = "ProTransfer v1 handshake transcript".toByteArray()
        val signature = ProTransferCrypto.signTranscript(transcript, trusted.private)
        assertTrue(ProTransferCrypto.verifyTranscript(transcript, signature, trusted.public))
        assertFalse(ProTransferCrypto.verifyTranscript(transcript, signature, attacker.public))
        assertFalse(ProTransferCrypto.verifyTranscript("tampered".toByteArray(), signature, trusted.public))
    }

    @Test fun modifiedCiphertextIsRejected() {
        val sender = ProTransferCrypto.newEphemeralKeyPair()
        val receiver = ProTransferCrypto.newEphemeralKeyPair()
        val key = ProTransferCrypto.deriveSessionKey(sender.private, receiver.public, ByteArray(32) { 19 })
        val sealed = ProTransferCrypto.seal("private transfer payload".toByteArray(), key, "chunk-0".toByteArray())
        val corrupted = sealed.copy(ciphertext = sealed.ciphertext.copyOf().also {
            it[it.lastIndex] = (it.last().toInt() xor 0x01).toByte()
        })
        try {
            ProTransferCrypto.open(corrupted, key, "chunk-0".toByteArray())
            fail("Modified ciphertext must be rejected")
        } catch (_: javax.crypto.AEADBadTagException) {
            // Expected: AES-GCM authentication rejects modified ciphertext.
        }
    }

    @Test fun wrongSessionKeyCannotDecryptPeerPayload() {
        val alice = ProTransferCrypto.newEphemeralKeyPair()
        val bob = ProTransferCrypto.newEphemeralKeyPair()
        val mallory = ProTransferCrypto.newEphemeralKeyPair()
        val salt = ByteArray(32) { 3 }
        val aliceBobKey = ProTransferCrypto.deriveSessionKey(alice.private, bob.public, salt)
        val aliceMalloryKey = ProTransferCrypto.deriveSessionKey(alice.private, mallory.public, salt)
        val sealed = ProTransferCrypto.seal("secret".toByteArray(), aliceBobKey, byteArrayOf(1, 2, 3))
        try {
            ProTransferCrypto.open(sealed, aliceMalloryKey, byteArrayOf(1, 2, 3))
            fail("Untrusted peer session key must not decrypt the payload")
        } catch (_: javax.crypto.AEADBadTagException) {
            // Expected: the authenticated session key is peer-specific.
        }
    }

    @Test fun invalidShortSaltIsRejected() {
        val local = ProTransferCrypto.newEphemeralKeyPair()
        val remote = ProTransferCrypto.newEphemeralKeyPair()
        try {
            ProTransferCrypto.deriveSessionKey(local.private, remote.public, ByteArray(8))
            fail("Short handshake salt must be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }
}
