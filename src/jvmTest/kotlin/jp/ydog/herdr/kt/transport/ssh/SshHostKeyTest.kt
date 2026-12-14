package jp.ydog.herdr.kt.transport.ssh

import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SshHostKeyTest {
    @Test
    fun computesTheOpenSshSha256FingerprintOfTheKeyBlob() {
        val key = SshHostKey.fromBlob(ED25519_VECTOR)

        assertEquals("ssh-ed25519", key.algorithm)
        assertEquals("SHA256:vbe+DELLn70n95xCjILL7Jz8FK2C4PzwJWjmIg9Zlbc", key.fingerprint)
        assertEquals("ssh-ed25519 SHA256:vbe+DELLn70n95xCjILL7Jz8FK2C4PzwJWjmIg9Zlbc", key.toString())
        assertContentEquals(ED25519_VECTOR, key.blob())
    }

    @Test
    fun copiesTheBlobOnTheWayInAndOut() {
        val blob = ED25519_VECTOR.copyOf()
        val key = SshHostKey.fromBlob(blob)
        blob.fill(0)
        val returned = key.blob()
        returned.fill(0)

        assertEquals("SHA256:vbe+DELLn70n95xCjILL7Jz8FK2C4PzwJWjmIg9Zlbc", key.fingerprint)
        assertContentEquals(ED25519_VECTOR, key.blob())
    }

    @Test
    fun rejectsBlobsThatAreNotOneLengthPrefixedAlgorithmName() {
        assertFailsWith<IllegalArgumentException> { SshHostKey.fromBlob(ByteArray(0)) }
        assertFailsWith<IllegalArgumentException> { SshHostKey.fromBlob(byteArrayOf(0, 0, 0, 9, 1, 2, 3)) }
        assertFailsWith<IllegalArgumentException> { SshHostKey.fromBlob(byteArrayOf(0, 0, 0, 2, 1, 2)) }
    }

    @Test
    fun identifiesAKeyByAlgorithmAndBlobContent() {
        val first = SshHostKey.fromBlob(ED25519_VECTOR)
        val same = SshHostKey.fromBlob(ED25519_VECTOR.copyOf())
        val other = SshHostKey.fromBlob(OTHER_ED25519_VECTOR)

        assertEquals(first, same)
        assertEquals(first.hashCode(), same.hashCode())
        assertNotEquals(first, other)
    }

    @Test
    fun inMemoryStoreSeparatesEndpointsAndKeepsSeveralAlgorithms() {
        val store = InMemorySshHostKeyStore()
        val first = SshHostKey.fromBlob(ED25519_VECTOR)
        val second = SshHostKey.fromBlob(OTHER_ED25519_VECTOR)

        assertTrue(store.keys("example.com", 22).isEmpty())
        store.record("example.com", 22, first)
        store.record("example.com", 2222, second)
        store.record("other.example.com", 22, second)

        assertEquals(listOf(first), store.keys("example.com", 22))
        assertEquals(listOf(second), store.keys("example.com", 2222))
        assertEquals(listOf(second), store.keys("other.example.com", 22))
        assertTrue(store.keys("example.com", 2200).isEmpty())
    }

    @Test
    fun inMemoryStoreReplacesOnlyTheSameAlgorithm() {
        val store = InMemorySshHostKeyStore()
        val first = SshHostKey.fromBlob(ED25519_VECTOR)
        val second = SshHostKey.fromBlob(OTHER_ED25519_VECTOR)
        val rsa = SshHostKey.fromBlob(RSA_VECTOR)

        store.record("example.com", 22, first)
        store.record("example.com", 22, rsa)
        store.record("example.com", 22, second)

        assertEquals(listOf(second, rsa), store.keys("example.com", 22).sortedBy { it.algorithm })
    }

    companion object {
        // ssh-keygen -t ed25519 -C herdr-sdk-vector; fingerprint via `ssh-keygen -l -E sha256`.
        val ED25519_VECTOR: ByteArray =
            Base64
                .getDecoder()
                .decode("AAAAC3NzaC1lZDI1NTE5AAAAIEG4sXX6lPWFhdgWyPNORkwWHAtHE2bV9XQrq3fL4Eb/")

        // ssh-keygen -t ed25519 -C second; fingerprint SHA256:bGbffVgez35Byg6kJH2yZixm7V0vl1jGbIhtEoRGCZg.
        val OTHER_ED25519_VECTOR: ByteArray =
            Base64
                .getDecoder()
                .decode("AAAAC3NzaC1lZDI1NTE5AAAAIE0qmzEUgfRJ9Ms/fUo5NYVUUsxKdpRruR9cU0AqVutf")

        // ssh-keygen -t rsa -b 2048 -C rsa-vector; fingerprint SHA256:f4rixgaoAni8RTCcIj8KGZTAQ22E2qn/8qoLGRDGjEU.
        val RSA_VECTOR: ByteArray =
            Base64
                .getDecoder()
                .decode(
                    "AAAAB3NzaC1yc2EAAAADAQABAAABAQCPMrBEuCY1NvZJZm9uyxr2vxquY7b5b3IESn/IX29nnQK8h6B" +
                        "Pxj9PADE3ZVVW5HKOI60IdxsN36OaM1BEnHsd61JCg2ZJOjuRUNk96MtavO16oVCr/6EH5aa12LNfqRF" +
                        "V+kpjrYzwk23bL8YecN2Ba4bGBY+SxGt6DgK7E+txVfVpfCEuYmFhtGS1N5TysZt4IA3urlhZY4KyMT" +
                        "dF3kCSoR2gMOLty/KUPb8A4X8pUHXeTv6hKOswQkDI+1yqLwgnMoUbyKL+CjW5nyiLVoUuhHu7WwhYa" +
                        "CEcyKn/iJ5holDaua3poZv1XO9/pkok4KI+BUZZhjjZFFWgT0DR+SG7",
                )
    }
}
