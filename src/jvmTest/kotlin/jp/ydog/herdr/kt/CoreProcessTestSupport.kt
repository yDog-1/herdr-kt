package jp.ydog.herdr.kt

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
    var exited = false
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
        exited = serverExited(server, pid)
        assertTrue(exited, "Core server PID $pid survived shutdown")
    } finally {
        if (!exited && server.isAlive && !isZombie(pid)) {
            server.destroyForcibly()
            serverExited(server, pid)
        }
    }
    return pid
}

/**
 * Whether the process has ended, directly or as an unreaped zombie.
 *
 * The lifecycle runner executes the workload in a private PID namespace whose init has already
 * exited, so a daemon that Core has stopped is reparented to PID 1 and stays a `Z` entry. A zombie
 * has ended but no one in the namespace can reap it, so `ProcessHandle.onExit` never completes.
 * Treating `Z` as exited verifies the stop without waiting for a completion that cannot happen.
 */
private fun serverExited(
    server: ProcessHandle,
    pid: Long,
): Boolean {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (System.nanoTime() < deadline) {
        if (!server.isAlive || isZombie(pid)) return true
        Thread.sleep(20)
    }
    return false
}

private fun isZombie(pid: Long): Boolean {
    val stat =
        java.io
            .File("/proc/$pid/stat")
            .takeIf { it.exists() }
            ?.readText()
            ?: return false
    return stat.substringAfterLast(") ", "").firstOrNull() == 'Z'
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
