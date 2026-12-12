package dev.herdr.sdk

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

internal fun stopIsolatedCoreServer(
    executable: String,
    environment: Map<String, String>,
): Long {
    val status = runCoreCommand(executable, environment, "server", "status")
    assertEquals(0, status.exitCode, status.stderr)
    val statusJson = Json.parseToJsonElement(status.stdout).jsonObject
    val pid =
        statusJson
            .getValue("pid")
            .jsonPrimitive.content
            .toLong()
    val server = ProcessHandle.of(pid).orElseThrow { AssertionError("Core server PID $pid is not running") }
    try {
        val stopped = runCoreCommand(executable, environment, "server", "stop")
        assertEquals(0, stopped.exitCode, stopped.stderr)
        val wasStopped =
            Json
                .parseToJsonElement(stopped.stdout)
                .jsonObject
                .getValue("stopped")
                .jsonPrimitive
                .content
                .toBoolean()
        assertTrue(wasStopped, "Core server stop did not report success")
        server.onExit().get(5, TimeUnit.SECONDS)
    } finally {
        if (server.isAlive) {
            server.destroyForcibly()
            server.onExit().get(5, TimeUnit.SECONDS)
        }
    }
    assertFalse(server.isAlive, "Core server PID $pid survived shutdown")
    return pid
}

private fun runCoreCommand(
    executable: String,
    environment: Map<String, String>,
    vararg arguments: String,
): CoreCommandResult {
    val builder = ProcessBuilder(listOf(executable) + arguments)
    builder.environment().clear()
    builder.environment().putAll(environment)
    val process = builder.start()
    try {
        assertTrue(process.waitFor(5, TimeUnit.SECONDS), "hc ${arguments.joinToString(" ")} timed out")
        val stdout = process.inputStream.bufferedReader().use { it.readText() }
        val stderr = process.errorStream.bufferedReader().use { it.readText() }
        return CoreCommandResult(process.exitValue(), stdout, stderr)
    } finally {
        if (process.isAlive) {
            process.destroyForcibly()
            process.waitFor(1, TimeUnit.SECONDS)
        }
    }
}

private data class CoreCommandResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
)
