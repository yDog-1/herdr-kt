package jp.ydog.herdr.kt.conformance

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PinnedCoreFixtureEnvironmentTest {
    @Test
    fun serverStopTimesOutWhenCommandKeepsOutputOpen() {
        val root = Files.createTempDirectory("fixture-stop-test")
        try {
            val binary = root.resolve("hc")
            Files.writeString(binary, "#!/bin/sh\nprintf 'waiting\\n'\nexec sleep 23\n")
            check(binary.toFile().setExecutable(true))
            val constructor =
                PinnedCoreFixture::class.java.getDeclaredConstructor(
                    Path::class.java,
                    Path::class.java,
                    String::class.java,
                    Map::class.java,
                )
            constructor.isAccessible = true
            val fixture = constructor.newInstance(root, binary, "test-hung-stop", mapOf("PATH" to System.getenv("PATH")))

            val failure = assertFailsWith<IllegalStateException> { fixture.stopServer() }
            assertTrue(failure.message.orEmpty().contains("server stop did not exit"), failure.message)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun inheritedCoreAndSshNamesAreDropped() {
        val base =
            mapOf(
                "PATH" to "/bin",
                "HC_HEARTBEAT_MS" to "100",
                "HC_FOREGROUND_MS" to "50",
                "HC_SPAWN_MS" to "1",
                "HC_SESSION" to "someone-elses",
                "HC_SOCKET" to "/tmp/socket",
                "HC_TERMINAL_ID" to "t9",
                "SSH_CONNECTION" to "1 2 3 4",
                "SSH_CLIENT" to "1 2 3",
                "SSH_TTY" to "/dev/pts/1",
            )

        val environment = inheritedCoreEnvironment(base)

        assertEquals("/bin", environment["PATH"])
        assertTrue(environment.keys.none { it.startsWith("HC_") }, "no HC_* name may leak: $environment")
        assertFalse("SSH_CONNECTION" in environment)
        assertFalse("SSH_CLIENT" in environment)
        assertFalse("SSH_TTY" in environment)
    }

    @Test
    fun explicitTimingPinsAreAppliedByTheCaller() {
        val environment = inheritedCoreEnvironment(mapOf("HC_HEARTBEAT_MS" to "100"))
        environment["HC_HEARTBEAT_MS"] = "60000"

        assertEquals("60000", environment["HC_HEARTBEAT_MS"])
    }
}
