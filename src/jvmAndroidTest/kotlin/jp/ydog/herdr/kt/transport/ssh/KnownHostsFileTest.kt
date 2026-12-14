package jp.ydog.herdr.kt.transport.ssh

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class KnownHostsFileTest {
    @Test
    fun matchesPlainEntriesOnlyForThePortTheyName() {
        val file = load(FIXTURE)

        assertEquals(1, file.keys("plain.example.com", 22).size)
        assertEquals(0, file.keys("plain.example.com", 2222).size)
        assertEquals(1, file.keys("port.example.com", 2222).size)
        assertEquals(0, file.keys("port.example.com", 22).size)
        assertEquals(SshHostKey.fromBlob(SshHostKeyTest.ED25519_VECTOR), file.keys("plain.example.com", 22).single())
    }

    @Test
    fun matchesHashedEntriesWithoutStoringTheHostName() {
        val file = load(FIXTURE)

        assertEquals(
            SshHostKey.fromBlob(SshHostKeyTest.OTHER_ED25519_VECTOR),
            file.keys("hashed.example.com", 22).single(),
        )
        assertTrue(file.keys("hashed.example.com", 2222).isEmpty())
        assertTrue(file.keys("other-hashed.example.com", 22).isEmpty())
    }

    @Test
    fun matchesWildcardsAndHonoursNegatedPatterns() {
        val file = load(FIXTURE)

        assertEquals(1, file.keys("one.example.net", 22).size)
        assertEquals(1, file.keys("two.example.net", 22).size)
        assertTrue(file.keys("bad.example.net", 22).isEmpty())
        assertTrue(file.keys("example.net", 22).isEmpty())
    }

    @Test
    fun ignoresMarkerLinesAndComments() {
        val file = load(FIXTURE)

        assertTrue(file.keys("revoked.example.com", 22).isEmpty())
        assertTrue(file.keys("authority.example.com", 22).isEmpty())
    }

    @Test
    fun recordingAKeyReplacesTheOldLineForThatEndpointAndAlgorithm() =
        withKnownHosts { file, path ->
            val replacement = SshHostKey.fromBlob(SshHostKeyTest.OTHER_ED25519_VECTOR)
            file.record("plain.example.com", 22, replacement)

            val reloaded = KnownHostsFile.load(path)
            assertEquals(listOf(replacement), reloaded.keys("plain.example.com", 22))
            assertEquals(1, reloaded.keys("port.example.com", 2222).size)
            val lines = Files.readAllLines(path).filter { it.isNotBlank() }
            assertEquals(1, lines.count { it.startsWith("plain.example.com ssh-ed25519 ") }, lines.toString())
            assertEquals(7, lines.size, "every other line is copied through")
        }

    @Test
    fun recordingReplacesAHashedEntryAndWritesItBackHashed() =
        withKnownHosts { file, path ->
            val replacement = SshHostKey.fromBlob(SshHostKeyTest.ED25519_VECTOR)
            file.record("hashed.example.com", 22, replacement)

            val hashedLines = Files.readAllLines(path).filter { it.startsWith("|1|") }
            assertEquals(1, hashedLines.size, hashedLines.toString())
            assertFalse(readUtf8(path).contains("hashed.example.com"))
            val reloaded = KnownHostsFile.load(path)
            assertEquals(listOf(replacement), reloaded.keys("hashed.example.com", 22))
        }

    @Test
    fun recordingKeepsHashedAndMarkerLinesVerbatim() =
        withKnownHosts { file, path ->
            file.record("plain.example.com", 22, SshHostKey.fromBlob(SshHostKeyTest.RSA_VECTOR))

            val written = readUtf8(path)
            assertTrue(written.contains("@revoked revoked.example.com"), written)
            assertTrue(written.contains(HASHED_LINE), written)
            assertFalse(written.contains("hashed.example.com"), "a hashed host name must stay hashed")
            assertEquals(1, KnownHostsFile.load(path).keys("hashed.example.com", 22).size)
        }

    @Test
    fun appendsNewKeysAndReloadsThem() {
        val root = Files.createTempDirectory("herdr-known-hosts-")
        val path = root.resolve("known_hosts")
        try {
            val file = KnownHostsFile.load(path)
            assertTrue(file.keys("new.example.com", 2222).isEmpty())

            file.record("new.example.com", 2222, SshHostKey.fromBlob(SshHostKeyTest.RSA_VECTOR))

            assertEquals(1, file.keys("new.example.com", 2222).size)
            val reloaded = KnownHostsFile.load(path)
            assertEquals(file.keys("new.example.com", 2222), reloaded.keys("new.example.com", 2222))
            val written = Files.readAllLines(path).filter { it.isNotBlank() }
            assertEquals(1, written.size)
            assertTrue(written.single().startsWith("[new.example.com]:2222 ssh-rsa "), written.single())
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun recordsTheDefaultPortWithoutBrackets() {
        val root = Files.createTempDirectory("herdr-known-hosts-")
        try {
            val path = root.resolve("known_hosts")
            KnownHostsFile
                .load(path)
                .record("default.example.com", 22, SshHostKey.fromBlob(SshHostKeyTest.ED25519_VECTOR))

            assertTrue(
                Files
                    .readAllLines(path)
                    .single()
                    .startsWith("default.example.com ssh-ed25519 "),
            )
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun temporaryKnownHostsFilesAreAbsentAfterSuccessAndInvalidParentFailure() {
        val root = Files.createTempDirectory("herdr-known-hosts-cleanup-")
        try {
            val path = root.resolve("known_hosts")
            KnownHostsFile.load(path).record("test.example", 22, SshHostKey.fromBlob(SshHostKeyTest.ED25519_VECTOR))
            assertEquals("test.example ssh-ed25519 $ED25519\n", Files.readString(path))
            Files.list(root).use { files ->
                assertFalse(files.anyMatch { it.fileName.toString().matches(Regex("\\.known_hosts.*\\.tmp")) })
            }
            val invalidParent = Files.writeString(root.resolve("not-a-directory"), "fixture")
            val invalid = KnownHostsFile.load(invalidParent.resolve("known_hosts"))
            assertFailsWith<IOException> {
                invalid.record("test.example", 22, SshHostKey.fromBlob(SshHostKeyTest.ED25519_VECTOR))
            }
            Files.list(root).use { files ->
                assertFalse(files.anyMatch { it.fileName.toString().matches(Regex("\\.known_hosts.*\\.tmp")) })
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun withKnownHosts(block: (KnownHostsFile, Path) -> Unit) {
        val root = Files.createTempDirectory("herdr-known-hosts-")
        try {
            val path: Path = root.resolve("known_hosts")
            path.writeText(FIXTURE)
            block(KnownHostsFile.load(path), path)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun load(fixture: String): KnownHostsFile {
        val root = Files.createTempDirectory("herdr-known-hosts-")
        try {
            val path: Path = root.resolve("known_hosts")
            path.writeText(fixture)
            return KnownHostsFile.load(path)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    companion object {
        private const val ED25519 = "AAAAC3NzaC1lZDI1NTE5AAAAIEG4sXX6lPWFhdgWyPNORkwWHAtHE2bV9XQrq3fL4Eb/"
        private const val OTHER = "AAAAC3NzaC1lZDI1NTE5AAAAIE0qmzEUgfRJ9Ms/fUo5NYVUUsxKdpRruR9cU0AqVutf"
        private const val RSA =
            "AAAAB3NzaC1yc2EAAAADAQABAAABAQCPMrBEuCY1NvZJZm9uyxr2vxquY7b5b3IESn/IX29nnQK8h6BPxj9PADE3ZVVW5HKOI60IdxsN36OaM1BEnHsd61JCg2ZJOjuRUNk96MtavO16oVCr/6EH5aa12LNfqRFV+kpjrYzwk23bL8YecN2Ba4bGBY+SxGt6DgK7E+txVfVpfCEuYmFhtGS1N5TysZt4IA3urlhZY4KyMTdF3kCSoR2gMOLty/KUPb8A4X8pUHXeTv6hKOswQkDI+1yqLwgnMoUbyKL+CjW5nyiLVoUuhHu7WwhYaCEcyKn/iJ5holDaua3poZv1XO9/pkok4KI+BUZZhjjZFFWgT0DR+SG7"

        private val HASHED_LINE =
            "|1|AAECAwQFBgcICQoLDA0ODxAREhM|tfTk2zfUwEOJq8/nQE8s/gLfc58 ssh-ed25519 $OTHER"

        private val FIXTURE =
            """
            # fixture for KnownHostsFileTest
            plain.example.com ssh-ed25519 $ED25519
            [port.example.com]:2222 ssh-ed25519 $OTHER
            $HASHED_LINE
            !bad.example.net,*.example.net ssh-ed25519 $ED25519
            @revoked revoked.example.com ssh-ed25519 $RSA
            @cert-authority authority.example.com ssh-ed25519 $RSA
            """.trimIndent()
    }
}
