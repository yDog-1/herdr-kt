package jp.ydog.herdr.kt.conformance

import jp.ydog.herdr.kt.rpc.generated.MachineAddRpc
import jp.ydog.herdr.kt.rpc.generated.MachineConnectRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKillRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutAbortRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutBeginRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutChunkRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutFinishRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalPutRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRmRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.session.FileTransferException
import jp.ydog.herdr.kt.session.HerdrSession
import jp.ydog.herdr.kt.session.RpcException
import jp.ydog.herdr.kt.session.putFile
import jp.ydog.herdr.kt.transport.ByteStreamTransport
import jp.ydog.herdr.kt.transport.LocalProcessTransport
import jp.ydog.herdr.kt.transport.writeFully
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PinnedCoreOfficialPutTransferProofTest {
    @Test
    fun localFileCollisionAndTerminalRemoval() =
        withSession { core, session, terminal ->
            val data = ByteArray(300_000) { it.toByte() }
            val first = TerminalPutRpc.put(session, encode(data), "shot.png", terminal)
            val firstPath = Path.of(first.path)
            assertTrue(firstPath.startsWith(core.scratch.resolve("state")))
            assertEquals("shot.png", firstPath.fileName.toString())
            assertEquals(data.size.toULong(), first.bytes)
            assertContentEquals(data, Files.readAllBytes(firstPath))
            val second = TerminalPutRpc.put(session, encode("second".toByteArray()), "shot.png", terminal)
            assertEquals("shot-2.png", Path.of(second.path).fileName.toString())
            assertContentEquals(data, Files.readAllBytes(firstPath))
            assertContentEquals("second".toByteArray(), Files.readAllBytes(Path.of(second.path)))
            TerminalKillRpc.kill(session, terminal)
            TerminalRmRpc.rm(session, terminal)
            assertFalse(Files.exists(firstPath))
            assertFalse(Files.exists(Path.of(second.path)))
        }

    @Test
    fun remoteFileAndOversizeRejectionKeepTheLineUsable() {
        PinnedCoreFixture.start().use { peer ->
            peer.connect()
            PinnedCoreFixture.start().use { core ->
                val script = peerRoute(core, peer)
                runBlocking {
                    withTimeout(60_000) {
                        val session =
                            HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                        try {
                            MachineAddRpc
                                .add(
                                    session,
                                    name = OptionalNullable.Value("rohan"),
                                    via = OptionalNullable.Value(script.toString()),
                                )
                            MachineConnectRpc.connect(session, "rohan")
                            val terminal =
                                TerminalRunRpc
                                    .run(
                                        session,
                                        argv = Optional.Value(listOf("sleep", "60")),
                                        on = OptionalNullable.Value("rohan"),
                                    ).address
                            val data = ByteArray(300_000) { it.toByte() }
                            val result = TerminalPutRpc.put(session, encode(data), "remote.png", terminal)
                            assertTrue(Path.of(result.path).startsWith(peer.scratch.resolve("state")))
                            assertEquals(300_000uL, result.bytes)
                            assertContentEquals(data, Files.readAllBytes(Path.of(result.path)))
                            for (size in listOf(9, 13)) {
                                assertFailsWith<FileTransferException> {
                                    session.putFile(terminal, "large", ByteArray(size shl 20))
                                }
                            }
                            assertKind("invalid_params") {
                                TerminalPutBeginRpc.putBegin(session, 9uL shl 20, "large", terminal, "1234567890abcdef")
                            }
                            val after = TerminalPutRpc.put(session, encode("small".toByteArray()), "after", terminal)
                            assertContentEquals("small".toByteArray(), Files.readAllBytes(Path.of(after.path)))
                        } finally {
                            session.close()
                        }
                    }
                }
            }
        }
    }

    @Test
    fun putCrossesTwoFixtureOwnedMachineLinks() {
        PinnedCoreFixture.start().use { end ->
            end.connect()
            PinnedCoreFixture.start().use { middle ->
                PinnedCoreFixture.start().use { origin ->
                    runBlocking {
                        withTimeout(60_000) {
                            val endSession = HerdrSession.connect(LocalProcessTransport.start(end.transportConfig()))
                            val middleSession =
                                HerdrSession.connect(LocalProcessTransport.start(middle.transportConfig()))
                            val session = HerdrSession.connect(LocalProcessTransport.start(origin.transportConfig()))
                            try {
                                val terminal =
                                    TerminalRunRpc.run(endSession, argv = Optional.Value(listOf("sleep", "60"))).address
                                addPeer(middleSession, "end", peerRoute(middle, end))
                                addPeer(session, "middle", peerRoute(origin, middle))
                                val bytes = "through two machines".toByteArray()
                                val result =
                                    TerminalPutRpc.put(session, encode(bytes), "two-hop.txt", "middle/end/$terminal")
                                assertTrue(Path.of(result.path).startsWith(end.scratch.resolve("state")))
                                assertEquals(bytes.size.toULong(), result.bytes)
                                assertContentEquals(bytes, Files.readAllBytes(Path.of(result.path)))
                            } finally {
                                session.close()
                                middleSession.close()
                                endSession.close()
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun failedRemotePutsDoNotEndTheMachineLine() {
        PinnedCoreFixture.start().use { peer ->
            peer.connect()
            PinnedCoreFixture.start().use { core ->
                runBlocking {
                    withTimeout(60_000) {
                        val session = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()))
                        try {
                            addPeer(session, "rohan", peerRoute(core, peer))
                            val finished =
                                TerminalRunRpc
                                    .run(
                                        session,
                                        argv = Optional.Value(listOf("sleep", "60")),
                                        on = OptionalNullable.Value("rohan"),
                                    ).address
                            TerminalKillRpc.kill(session, finished)
                            repeat(100) {
                                assertKind("finished") { TerminalPutRpc.put(session, "eA==", "x", finished) }
                            }
                            val live =
                                TerminalRunRpc
                                    .run(
                                        session,
                                        argv = Optional.Value(listOf("sleep", "60")),
                                        on = OptionalNullable.Value("rohan"),
                                    ).address
                            val result = TerminalPutRpc.put(session, "b2s=", "ok.txt", live)
                            assertTrue(Path.of(result.path).startsWith(peer.scratch.resolve("state")))
                            assertContentEquals("ok".toByteArray(), Files.readAllBytes(Path.of(result.path)))
                        } finally {
                            session.close()
                        }
                    }
                }
            }
        }
    }

    @Test
    fun cancellationAfterFirstChunkDoesNotPublishAndNextPutSucceeds() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(60_000) {
                    val gate = SecondChunkGate(LocalProcessTransport.start(core.transportConfig()))
                    val session = HerdrSession.connect(gate, framed = true)
                    try {
                        val terminal = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "60"))).address
                        val control = session.putFile(terminal, "control", "control".toByteArray())
                        val dir = Path.of(control.path).parent
                        val upload =
                            launch {
                                session.putFile(terminal, "cancelled", ByteArray(1_048_577) { 7 }, "abcdef0123456789")
                            }
                        withTimeout(10_000) { gate.blocked.await() }
                        upload.cancelAndJoin()
                        assertTrue(upload.isCancelled)
                        assertFalse(Files.exists(dir.resolve("cancelled")))
                        val fresh =
                            HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                        try {
                            val next = fresh.putFile(terminal, "next", "next".toByteArray())
                            assertContentEquals("next".toByteArray(), Files.readAllBytes(Path.of(next.path)))
                            assertFalse(Files.exists(dir.resolve("cancelled")))
                        } finally {
                            fresh.close()
                        }
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    @Test
    fun concurrentRemotePutsKeepAnsweringWhileOnePieceIsHeld() {
        PinnedCoreFixture.start().use { peer ->
            peer.connect()
            PinnedCoreFixture.start().use { core ->
                val gate = core.scratch.resolve("release")
                val held = core.scratch.resolve("held")
                assertEquals(0, ProcessBuilder("mkfifo", gate.toString()).start().waitFor())
                val route = gatedPeerRoute(core, peer, gate, held)
                runBlocking {
                    withTimeout(60_000) {
                        val session =
                            HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                        try {
                            addPeer(session, "rohan", route)
                            val terminal =
                                TerminalRunRpc
                                    .run(
                                        session,
                                        argv = Optional.Value(listOf("sleep", "60")),
                                        on = OptionalNullable.Value("rohan"),
                                    ).address
                            kotlinx.coroutines.coroutineScope {
                                val uploads =
                                    (0 until 20).map { n ->
                                        async {
                                            val data = encode(ByteArray(4096) { n.toByte() })
                                            TerminalPutRpc.put(session, data, "$n.bin", terminal)
                                        }
                                    }
                                try {
                                    withTimeout(10_000) { while (!Files.exists(held)) delay(10) }
                                    assertTrue(uploads.any { !it.isCompleted })
                                    val record = withTimeout(5_000) { TerminalGetRpc.get(session, terminal) }
                                    assertEquals(terminal, record.address)
                                } finally {
                                    if (Files.exists(held)) {
                                        withContext(Dispatchers.IO) { Files.write(gate, byteArrayOf(1)) }
                                    }
                                }
                                uploads.awaitAll().forEachIndexed { n, result ->
                                    assertTrue(Path.of(result.path).startsWith(peer.scratch.resolve("state")))
                                    assertContentEquals(
                                        ByteArray(4096) { n.toByte() },
                                        Files.readAllBytes(Path.of(result.path)),
                                    )
                                }
                            }
                        } finally {
                            session.close()
                        }
                    }
                }
            }
        }
    }
}

class PinnedCoreOfficialPutFaultProofTest {
    @Test
    fun lateBlockedPieceDoesNotDamageReusedHandle() =
        withSession { _, session, first ->
            val second = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "60"))).address
            val control = TerminalPutRpc.put(session, "eA==", "control", first)
            val handle = "eeeeeeeeeeeeeeee"
            TerminalPutBeginRpc.putBegin(session, 3u, "old", first, handle)
            val part = Path.of(control.path).parent.resolve(".hc-put-$handle")
            Files.delete(part)
            assertEquals(0, ProcessBuilder("mkfifo", part.toString()).start().waitFor())
            kotlinx.coroutines.coroutineScope {
                val old = async { runCatching { TerminalPutChunkRpc.putChunk(session, "b2xk", 0u, handle) } }
                withTimeout(10_000) {
                    while (true) {
                        val error =
                            assertFailsWith<RpcException> {
                                TerminalPutChunkRpc.putChunk(session, "Zm91cg==", 0u, handle)
                            }
                        if (error.message.orEmpty().contains("next piece starts")) break
                        delay(10)
                    }
                }
                TerminalPutAbortRpc.putAbort(session, handle)
                assertEquals(handle, TerminalPutBeginRpc.putBegin(session, 3u, "new", second, handle).transfer)
                withContext(Dispatchers.IO) { Files.newInputStream(part).use { it.readNBytes(3) } }
                withTimeout(10_000) { old.await() }
                assertEquals(3uL, TerminalPutChunkRpc.putChunk(session, "bmV3", 0u, handle).bytes)
                val done = TerminalPutFinishRpc.putFinish(session, handle)
                assertContentEquals("new".toByteArray(), Files.readAllBytes(Path.of(done.path)))
            }
        }

    @Test
    fun delayedPieceReplyReleasesTheLaneAfterFailure() = replyFaultTest(drop = false)

    @Test
    fun missingPieceReplyRetiresTheLineAndLaterPutSucceeds() = replyFaultTest(drop = true)

    // Keep fault setup, held reply and recovery in one causal sequence.
    @Suppress("LongMethod")
    private fun replyFaultTest(drop: Boolean) {
        PinnedCoreFixture.start().use { peer ->
            peer.connect()
            PinnedCoreFixture.start().use { core ->
                val config = core.scratch.resolve("config/herdr-core/config.toml")
                Files.createDirectories(config.parent)
                Files.writeString(config, "machine_timeout = 1\n")
                val held = core.scratch.resolve("held-reply")
                val gate = core.scratch.resolve("release-reply")
                if (!drop) assertEquals(0, ProcessBuilder("mkfifo", gate.toString()).start().waitFor())
                val route = replyFaultRoute(core, peer, held, gate, drop)
                runBlocking {
                    withTimeout(30_000) {
                        val session =
                            HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                        try {
                            addPeer(session, "rohan", route)
                            val terminal =
                                TerminalRunRpc
                                    .run(
                                        session,
                                        argv = Optional.Value(listOf("sleep", "60")),
                                        on = OptionalNullable.Value("rohan"),
                                    ).address
                            val failure =
                                assertFailsWith<RpcException> {
                                    TerminalPutRpc.put(session, "eA==", "failed", terminal)
                                }
                            assertTrue(Files.exists(held))
                            assertEquals(
                                "unavailable",
                                failure.data!!
                                    .jsonObject
                                    .getValue("kind")
                                    .jsonPrimitive.content,
                            )
                            assertTrue(failure.message.orEmpty().contains("a piece"), failure.message)
                            assertEquals(terminal, TerminalGetRpc.get(session, terminal).address)
                            if (!drop) {
                                assertKind("unavailable") { TerminalPutRpc.put(session, "eA==", "blocked", terminal) }
                                withContext(Dispatchers.IO) { Files.write(gate, byteArrayOf(1)) }
                            }
                            val result =
                                withTimeout(15_000) {
                                    var done: jp.ydog.herdr.kt.rpc.generated.PutResult? = null
                                    while (done == null) {
                                        try {
                                            done = TerminalPutRpc.put(session, "YWZ0ZXI=", "after", terminal)
                                        } catch (error: RpcException) {
                                            assertEquals(
                                                "unavailable",
                                                error.data!!
                                                    .jsonObject
                                                    .getValue("kind")
                                                    .jsonPrimitive.content,
                                            )
                                            delay(50)
                                        }
                                    }
                                    done
                                }
                            assertContentEquals("after".toByteArray(), Files.readAllBytes(Path.of(result.path)))
                        } finally {
                            session.close()
                        }
                    }
                }
            }
        }
    }

    @Test
    fun chunkedCollisionAndDisconnectReleaseTheHandle() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(60_000) {
                    val session =
                        HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                    val handle = "cccccccccccccccc"
                    val terminal =
                        try {
                            val address =
                                TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "60"))).address
                            val first = session.putFile(address, "a.png", "old".toByteArray())
                            val second = session.putFile(address, "a.png", "new".toByteArray())
                            assertEquals("a-2.png", Path.of(second.path).fileName.toString())
                            assertContentEquals("old".toByteArray(), Files.readAllBytes(Path.of(first.path)))
                            assertContentEquals("new".toByteArray(), Files.readAllBytes(Path.of(second.path)))
                            TerminalPutBeginRpc.putBegin(session, 3u, "abandoned", address, handle)
                            TerminalPutChunkRpc.putChunk(session, "b2xk", 0u, handle)
                            address
                        } finally {
                            session.close()
                        }
                    val fresh = HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                    try {
                        withTimeout(10_000) {
                            while (true) {
                                try {
                                    TerminalPutBeginRpc.putBegin(fresh, 3u, "replacement", terminal, handle)
                                    break
                                } catch (error: RpcException) {
                                    assertEquals(
                                        "invalid_params",
                                        error.data!!
                                            .jsonObject
                                            .getValue("kind")
                                            .jsonPrimitive.content,
                                    )
                                    delay(20)
                                }
                            }
                        }
                        TerminalPutChunkRpc.putChunk(fresh, "bmV3", 0u, handle)
                        val result = TerminalPutFinishRpc.putFinish(fresh, handle)
                        assertContentEquals("new".toByteArray(), Files.readAllBytes(Path.of(result.path)))
                        assertFalse(Files.exists(Path.of(result.path).resolveSibling("abandoned")))
                    } finally {
                        fresh.close()
                    }
                }
            }
        }
    }

    @Test
    fun transferCapacityIsReleasedByAbort() =
        withSession { _, session, terminal ->
            val handles = (0 until 17).map { it.toString(16).padStart(16, '0') }
            for (handle in handles.take(16)) {
                assertEquals(handle, TerminalPutBeginRpc.putBegin(session, 1u, "x", terminal, handle).transfer)
            }
            assertKind("unavailable") { TerminalPutBeginRpc.putBegin(session, 1u, "x", terminal, handles.last()) }
            TerminalPutAbortRpc.putAbort(session, handles.first())
            assertEquals(
                handles.last(),
                TerminalPutBeginRpc.putBegin(session, 1u, "next", terminal, handles.last()).transfer,
            )
            assertEquals(1uL, TerminalPutChunkRpc.putChunk(session, "eA==", 0u, handles.last()).bytes)
            val result = TerminalPutFinishRpc.putFinish(session, handles.last())
            assertContentEquals("x".toByteArray(), Files.readAllBytes(Path.of(result.path)))
        }

    @Test
    fun malformedBeginsAndUnansweredAbortNotificationsLeaveConnectionUsable() {
        PinnedCoreFixture.start().use { core ->
            runBlocking {
                withTimeout(60_000) {
                    val transport = LocalProcessTransport.start(core.transportConfig())
                    val session = HerdrSession.connect(transport, framed = true)
                    try {
                        val terminal = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "60"))).address
                        repeat(100) { n ->
                            val handle = n.toString(16).padStart(16, '0')
                            assertKind("invalid_params") {
                                session.call(
                                    "terminal.put_begin",
                                    buildJsonObject {
                                        put("transfer", handle)
                                        put("bytes", "many")
                                    },
                                )
                            }
                        }
                        repeat(100) { n ->
                            val handle = n.toString(16).padStart(16, '0')
                            val body =
                                """{"jsonrpc":"2.0","method":"terminal.put_abort","params":{"transfer":"$handle"}}"""
                                    .toByteArray()
                            val frame =
                                ByteBuffer
                                    .allocate(9 + body.size)
                                    .order(ByteOrder.LITTLE_ENDIAN)
                                    .putInt(0)
                                    .put(0)
                                    .putInt(body.size)
                                    .put(body)
                                    .array()
                            transport.writeFully(frame)
                        }
                        session.call("server.status")
                        val handle = "0000000000000005"
                        assertEquals(
                            handle,
                            TerminalPutBeginRpc.putBegin(session, 1u, "next", terminal, handle).transfer,
                        )
                        assertEquals(1uL, TerminalPutChunkRpc.putChunk(session, "eA==", 0u, handle).bytes)
                        val result = TerminalPutFinishRpc.putFinish(session, handle)
                        assertContentEquals("x".toByteArray(), Files.readAllBytes(Path.of(result.path)))
                    } finally {
                        session.close()
                    }
                }
            }
        }
    }

    @Test
    fun invalidBase64AndUnsafeNames() =
        withSession { _, session, terminal ->
            assertKind("invalid_params") { TerminalPutRpc.put(session, "not base64!", "bad", terminal) }
            val safe = TerminalPutRpc.put(session, "aGkh", "../../etc/pass wd.png", terminal)
            assertEquals("pass_wd.png", Path.of(safe.path).fileName.toString())
            assertContentEquals("hi!".toByteArray(), Files.readAllBytes(Path.of(safe.path)))
            val empty = TerminalPutRpc.put(session, "", "..", terminal)
            assertEquals("file", Path.of(empty.path).fileName.toString())
            assertContentEquals(byteArrayOf(), Files.readAllBytes(Path.of(empty.path)))
        }

    @Test
    fun invalidPiecesAndEarlyFinishDoNotPublish() =
        withSession { core, session, terminal ->
            val handle = "aaaaaaaaaaaaaaaa"
            assertKind("invalid_params") { TerminalPutBeginRpc.putBegin(session, 9uL shl 20, "bad", terminal, handle) }
            assertKind("invalid_params") {
                TerminalPutBeginRpc.putBegin(session, 6u, "bad", terminal, "../not-hex-at-all")
            }
            assertEquals(handle, TerminalPutBeginRpc.putBegin(session, 6u, "a.png", terminal, handle).transfer)
            assertKind("invalid_params") { TerminalPutBeginRpc.putBegin(session, 6u, "a.png", terminal, handle) }
            assertKind("invalid_params") {
                TerminalPutChunkRpc.putChunk(session, encode("abc".toByteArray()), 1u, handle)
            }
            assertKind("invalid_params") {
                TerminalPutChunkRpc.putChunk(session, encode("abcdefg".toByteArray()), 0u, handle)
            }
            assertEquals(3uL, TerminalPutChunkRpc.putChunk(session, encode("abc".toByteArray()), 0u, handle).bytes)
            assertKind("invalid_params") { TerminalPutFinishRpc.putFinish(session, handle) }
            assertKind("not_found") { TerminalPutChunkRpc.putChunk(session, encode("def".toByteArray()), 3u, handle) }
            val next = "bbbbbbbbbbbbbbbb"
            TerminalPutBeginRpc.putBegin(session, 3u, "a.png", terminal, next)
            assertEquals(3uL, TerminalPutChunkRpc.putChunk(session, encode("new".toByteArray()), 0u, next).bytes)
            val done = TerminalPutFinishRpc.putFinish(session, next)
            assertTrue(Path.of(done.path).startsWith(core.scratch))
            assertContentEquals("new".toByteArray(), Files.readAllBytes(Path.of(done.path)))
        }

    @Test
    fun finishedTerminalDropsItsTransfer() =
        withSession { _, session, terminal ->
            val handle = "dddddddddddddddd"
            TerminalPutBeginRpc.putBegin(session, 6u, "x.png", terminal, handle)
            TerminalKillRpc.kill(session, terminal)
            assertKind("finished") { TerminalPutChunkRpc.putChunk(session, "YWJj", 0u, handle) }
            assertKind("not_found") { TerminalPutChunkRpc.putChunk(session, "YWJj", 0u, handle) }
        }

    @Test
    fun malformedBeginsAndUnknownAbortsLeaveConnectionUsable() =
        withSession { _, session, terminal ->
            repeat(100) { n ->
                val handle = n.toString(16).padStart(16, '0')
                assertKind("invalid_params") {
                    session.call(
                        "terminal.put_begin",
                        buildJsonObject {
                            put("transfer", handle)
                            put("bytes", "many")
                        },
                    )
                }
                TerminalPutAbortRpc.putAbort(session, handle)
            }
            for (bad in listOf("not hex at all!", "a".repeat(100_000))) {
                assertKind("invalid_params") { TerminalPutAbortRpc.putAbort(session, bad) }
            }
            val handle = "0000000000000005"
            assertEquals(handle, TerminalPutBeginRpc.putBegin(session, 1u, "x.png", terminal, handle).transfer)
            assertEquals(1uL, TerminalPutChunkRpc.putChunk(session, "eA==", 0u, handle).bytes)
            val done = TerminalPutFinishRpc.putFinish(session, handle)
            assertContentEquals(byteArrayOf('x'.code.toByte()), Files.readAllBytes(Path.of(done.path)))
        }

    @Test
    fun concurrentBeginsWithOneHandleHaveOneWinner() =
        withSession { _, session, terminal ->
            val other = TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "60"))).address
            val handle = "eeeeeeeeeeeeeeee"
            val results =
                kotlinx.coroutines.coroutineScope {
                    listOf(terminal, other)
                        .map { address ->
                            async {
                                runCatching { TerminalPutBeginRpc.putBegin(session, 3u, "x.png", address, handle) }
                            }
                        }.awaitAll()
                }
            assertEquals(1, results.count { it.isSuccess })
            assertEquals(1, results.count { it.exceptionOrNull() is RpcException })
            assertEquals(3uL, TerminalPutChunkRpc.putChunk(session, "bmV3", 0u, handle).bytes)
            val done = TerminalPutFinishRpc.putFinish(session, handle)
            assertContentEquals("new".toByteArray(), Files.readAllBytes(Path.of(done.path)))
        }
}

private class SecondChunkGate(
    private val delegate: ByteStreamTransport,
) : ByteStreamTransport by delegate {
    val blocked = CompletableDeferred<Unit>()
    private var chunks = 0

    override suspend fun write(
        source: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val prefix = source.decodeToString(offset, minOf(offset + length, offset + 256))
        if (prefix.contains("terminal.put_chunk") && ++chunks == 3) {
            blocked.complete(Unit)
            awaitCancellation()
        }
        return delegate.write(source, offset, length)
    }
}

private suspend fun addPeer(
    session: HerdrSession,
    name: String,
    route: Path,
) {
    MachineAddRpc.add(session, name = OptionalNullable.Value(name), via = OptionalNullable.Value(route.toString()))
    MachineConnectRpc.connect(session, name)
}

private fun replyFaultRoute(
    core: PinnedCoreFixture,
    peer: PinnedCoreFixture,
    held: Path,
    gate: Path,
    drop: Boolean,
): Path {
    val config = peer.transportConfig()
    val filter = core.scratch.resolve("reply-filter.py")
    Files.writeString(
        filter,
        """
import os, struct, sys, threading
lock = threading.Lock()
def send(data):
    with lock:
        os.write(1, data)
def read(n):
    data = b''
    while len(data) < n:
        part = os.read(0, n-len(data))
        if not part: return None
        data += part
    return data
line = b''
while not line.endswith(b'\n'):
    part = read(1)
    if part is None: sys.exit(0)
    line += part
send(line)
def release(frame):
    with open(sys.argv[2], 'rb') as fifo: fifo.read(1)
    send(frame)
while True:
    header = read(9)
    if header is None: break
    body = read(struct.unpack('<IBI', header)[2])
    if body is None: break
    if b'"result":{"bytes":' in body and not os.path.exists(sys.argv[1]):
        open(sys.argv[1], 'wb').close()
        if sys.argv[3] == 'hold':
            threading.Thread(target=release, args=(header + body,), daemon=True).start()
    else: send(header + body)
        """.trimIndent(),
    )
    val route = core.scratch.resolve("reply-route")
    val exports =
        listOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "HC_SESSION")
            .joinToString("\n") { "export $it='${config.environment.getValue(it)}'" }
    val mode = if (drop) "drop" else "hold"
    Files.writeString(
        route,
        """#!/bin/sh
        |$exports
        |cd '${peer.scratch}'
        |'${config.executable}' connect | python3 '$filter' '$held' '$gate' '$mode'
        |
        """.trimMargin(),
    )
    Files.setPosixFilePermissions(route, PosixFilePermissions.fromString("rwx------"))
    return route
}

private fun gatedPeerRoute(
    core: PinnedCoreFixture,
    peer: PinnedCoreFixture,
    gate: Path,
    held: Path,
): Path {
    val config = peer.transportConfig()
    val proxy = core.scratch.resolve("proxy.py")
    Files.writeString(
        proxy,
        """
import os, struct, subprocess, sys, threading
child = subprocess.Popen([sys.argv[1], 'connect'], stdin=subprocess.PIPE)
lock = threading.Lock()
def send(data):
    with lock:
        child.stdin.write(data)
        child.stdin.flush()
def read(n):
    data = b''
    while len(data) < n:
        part = os.read(0, n-len(data))
        if not part: return None
        data += part
    return data
line = b''
while not line.endswith(b'\n'):
    part = read(1)
    if part is None: sys.exit(0)
    line += part
send(line)
def release(frame):
    open(sys.argv[3], 'wb').close()
    with open(sys.argv[2], 'rb') as fifo: fifo.read(1)
    send(frame)
seen = False
while True:
    header = read(9)
    if header is None: break
    payload = read(struct.unpack('<IBI', header)[2])
    if payload is None: break
    if not seen and b'terminal.put_chunk' in payload:
        seen = True
        threading.Thread(target=release, args=(header + payload,), daemon=True).start()
    else: send(header + payload)
child.stdin.close()
        """.trimIndent(),
    )
    val script = core.scratch.resolve("gated-peer-route")
    val exports =
        listOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "HC_SESSION")
            .joinToString("\n") { "export $it='${config.environment.getValue(it)}'" }
    Files
        .writeString(
            script,
            """#!/bin/sh
                |$exports
                |cd '${peer.scratch}'
                |exec python3 '$proxy' '${config.executable}' '$gate' '$held'
                |
            """.trimMargin(),
        )
    Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"))
    return script
}

private fun peerRoute(
    core: PinnedCoreFixture,
    peer: PinnedCoreFixture,
): Path {
    val config = peer.transportConfig()
    val script = core.scratch.resolve("peer-route")
    val exports =
        listOf("HOME", "XDG_RUNTIME_DIR", "XDG_STATE_HOME", "XDG_CONFIG_HOME", "HC_SESSION")
            .joinToString("\n") { "export $it='${config.environment.getValue(it)}'" }
    Files.writeString(
        script,
        """#!/bin/sh
            |$exports
            |cd '${peer.scratch}'
            |exec '${config.executable}' connect
            |
        """.trimMargin(),
    )
    Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"))
    return script
}

private fun withSession(block: suspend (PinnedCoreFixture, HerdrSession, String) -> Unit) {
    PinnedCoreFixture.start().use { core ->
        runBlocking {
            withTimeout(60_000) {
                val session =
                    HerdrSession.connect(LocalProcessTransport.start(core.transportConfig()), framed = true)
                try {
                    val terminal =
                        TerminalRunRpc.run(session, argv = Optional.Value(listOf("sleep", "60"))).address
                    block(core, session, terminal)
                } finally {
                    session.close()
                }
            }
        }
    }
}

private suspend fun assertKind(
    kind: String,
    block: suspend () -> Unit,
) {
    val error = assertFailsWith<RpcException> { block() }
    assertEquals(
        kind,
        error.data!!
            .jsonObject
            .getValue("kind")
            .jsonPrimitive.content,
    )
}

private fun encode(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
