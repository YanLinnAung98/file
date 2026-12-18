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
