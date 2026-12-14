package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.protocol.BinaryFrame
import jp.ydog.herdr.kt.protocol.BinaryFrameCodec
import jp.ydog.herdr.kt.rpc.generated.Children
import jp.ydog.herdr.kt.rpc.generated.Display
import jp.ydog.herdr.kt.rpc.generated.DocSetRpc
import jp.ydog.herdr.kt.rpc.generated.Edit
import jp.ydog.herdr.kt.rpc.generated.FileEditRpc
import jp.ydog.herdr.kt.rpc.generated.IdleOrWorking
import jp.ydog.herdr.kt.rpc.generated.InitialSize
import jp.ydog.herdr.kt.rpc.generated.MachineExecRpc
import jp.ydog.herdr.kt.rpc.generated.MachineListRpc
import jp.ydog.herdr.kt.rpc.generated.Optional
import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.RpcDiscoverRpc
import jp.ydog.herdr.kt.rpc.generated.Status
import jp.ydog.herdr.kt.rpc.generated.Terminal
import jp.ydog.herdr.kt.rpc.generated.TerminalAttachRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalGetRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalKeysRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalLabelRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalListRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalRunRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalSendRpc
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

private const val EMPTY_TERMINAL_LIST = """{"terminals":[],"hidden_finished":0,"machines":[]}"""
private const val TERMINAL_BASIC =
    """{"address":"t1","labels":{},"argv":[],"cwd":"/tmp","state":"live","created_ms":1,""" +
        """"screen":"exact","cols":80,"rows":24}"""
private const val MACHINE_VIEW_BASIC =
    """{"name":"rohan","target":"vps","id":"m1","host":"h1","version":"0.1.23","state":"connected"}"""

private val RECORDED_RESULTS =
    mapOf(
        "terminal.list" to EMPTY_TERMINAL_LIST,
        "terminal.label" to TERMINAL_BASIC,
        "terminal.wait" to """{"terminal":"t1","ended":true,"reason":"exit","turn":0,"children":[]}""",
        "terminal.send" to """{"turn":0}""",
        "terminal.keys" to """{"turn":0}""",
        "terminal.run" to TERMINAL_BASIC,
        "file.edit" to """{"path":"/tmp/a.txt","bytes":12}""",
        "machine.exec" to """{"stdout":"","stderr":"","truncated":false,"timed_out":false,"ms":1}""",
        "doc.set" to """{"version":1}""",
    )

private suspend fun recordingSession(seen: MutableList<JsonObject>): HerdrSession =
    HerdrSession.connect(
        ScriptedTransport { request, _ ->
            val id = request.requestId()
            when (request.methodName()) {
                "hello" -> {
                    plainResult(id, helloResult())
                }

                else -> {
                    seen += request.getValue("params").jsonObject
                    plainResult(id, RECORDED_RESULTS.getValue(request.methodName()))
                }
            }
        },
    )

class OptionalMemberRpcTest {
    @Test
    fun terminalListDistinguishesOmittedFromSuppliedOptional(): Unit =
        runBlocking {
            val seen = mutableListOf<JsonObject>()
            val session = recordingSession(seen)
            try {
                TerminalListRpc.list(session)
                TerminalListRpc.list(session, all = Optional.Value(true))
                TerminalListRpc.list(
                    session,
                    all = Optional.Value(false),
                    labels = Optional.Value(mapOf("k" to "v")),
                )
                assertEquals(
                    listOf(
                        "{}",
                        """{"all":true}""",
                        """{"all":false,"labels":{"k":"v"}}""",
                    ),
                    seen.map { it.toString() },
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun machineViewKeepsOmittedSuppliedAndRejectedNullApart(): Unit =
        runBlocking {
            val omitted = MachineListRpc.list(sessionReplying(MACHINE_VIEW_BASIC))
            val machine = omitted.machines.single()
            assertEquals(Optional.Omitted, machine.temporary)
            assertEquals(OptionalNullable.Omitted, machine.keepsRunningAfterLogout)

            val supplied =
                MachineListRpc
                    .list(
                        sessionReplying(
                            MACHINE_VIEW_BASIC.dropLast(1) +
                                ""","temporary":false,"keeps_running_after_logout":null}""",
                        ),
                    ).machines
                    .single()
            assertEquals(Optional.Value(false), supplied.temporary)
            assertEquals(OptionalNullable.Null, supplied.keepsRunningAfterLogout)

            val invalid =
                sessionReplying(
                    MACHINE_VIEW_BASIC.dropLast(1) + ""","temporary":null}""",
                )
            try {
                val failure = assertFailsWith<IllegalArgumentException> { MachineListRpc.list(invalid) }
                assertTrue(failure.message.orEmpty().contains("temporary"))
            } finally {
                invalid.close()
            }
        }
}

class DictionaryAndEnumRpcTest {
    @Test
    fun terminalLabelEncodesRequiredDictionary(): Unit =
        runBlocking {
            val seen = mutableListOf<JsonObject>()
            val session = recordingSession(seen)
            try {
                TerminalLabelRpc.label(session, terminal = "t1", labels = mapOf("app" to "chat", "mode" to "dev"))
                val params = seen.single()
                assertEquals("""{"app":"chat","mode":"dev"}""", params.getValue("labels").toString())
                assertEquals("t1", params.getValue("terminal").jsonPrimitive.content)
            } finally {
                session.close()
            }
        }

    @Test
    fun terminalWaitEncodesEnumValuesIncludingUnknownWords(): Unit =
        runBlocking {
            val seen = mutableListOf<JsonObject>()
            val session = recordingSession(seen)
            try {
                TerminalWaitRpc.wait(session, children = OptionalNullable.Value(Children.All))
                TerminalWaitRpc.wait(session, children = OptionalNullable.Value(Children.Unknown("none")))
                assertEquals("""{"children":"all"}""", seen[0].toString())
                assertEquals("""{"children":"none"}""", seen[1].toString())
            } finally {
                session.close()
            }
        }

    @Test
    fun terminalSendEncodesEnumAndBacktickedParameter(): Unit =
        runBlocking {
            val seen = mutableListOf<JsonObject>()
            val session = recordingSession(seen)
            try {
                TerminalSendRpc.send(
                    session,
                    terminal = "t1",
                    text = "hello",
                    force = Optional.Value(true),
                    `if` = OptionalNullable.Value(IdleOrWorking.Working),
                )
                assertEquals(
                    """{"terminal":"t1","text":"hello","force":true,"if":"working"}""",
                    seen.single().toString(),
                )
            } finally {
                session.close()
            }
        }
}

class NonScalarParameterRpcTest {
    @Test
    fun fileEditEncodesArrayOfReferencedModels(): Unit =
        runBlocking {
            val seen = mutableListOf<JsonObject>()
            val session = recordingSession(seen)
            try {
                FileEditRpc.edit(
                    session,
                    path = "/tmp/a.txt",
                    edits = listOf(Edit(old = "alpha", new = "beta"), Edit(old = "gamma", new = "delta")),
                )
                assertEquals(
                    """{"edits":[{"old":"alpha","new":"beta"},{"old":"gamma","new":"delta"}],"path":"/tmp/a.txt"}""",
                    seen.single().toString(),
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun machineExecEncodesDictionaryArrayAndDouble(): Unit =
        runBlocking {
            val seen = mutableListOf<JsonObject>()
            val session = recordingSession(seen)
            try {
                MachineExecRpc.exec(
                    session,
                    argv = Optional.Value(listOf("/bin/sh", "-c", "printf hi")),
                    env = Optional.Value(mapOf("K" to "V")),
                    timeout = OptionalNullable.Value(2.5),
                )
                assertEquals(
                    """{"argv":["/bin/sh","-c","printf hi"],"env":{"K":"V"},"timeout":2.5}""",
                    seen.single().toString(),
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun terminalRunEncodesNullableReferencesAndUnsignedSize(): Unit =
        runBlocking {
            val seen = mutableListOf<JsonObject>()
            val session = recordingSession(seen)
            try {
                TerminalRunRpc.run(
                    session,
                    display = OptionalNullable.Value(Display(fg = OptionalNullable.Value("#ffffff"))),
                    size = OptionalNullable.Value(InitialSize(cols = 80u.toUShort(), rows = 24u.toUShort())),
                    labels = Optional.Value(mapOf("k" to "v")),
                    wait = Optional.Value(false),
                )
                assertEquals(
                    """{"display":{"fg":"#ffffff"},"labels":{"k":"v"},"size":{"cols":80,"rows":24},"wait":false}""",
                    seen.single().toString(),
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun machineExecRejectsNonFiniteDoubleBeforeSending(): Unit =
        runBlocking {
            val seen = mutableListOf<JsonObject>()
            val session = recordingSession(seen)
            try {
                assertFailsWith<IllegalArgumentException> {
                    MachineExecRpc.exec(session, timeout = OptionalNullable.Value(Double.NaN))
                }
                assertTrue(seen.isEmpty(), "a non-finite double must not reach the wire")
            } finally {
                session.close()
            }
        }

    @Test
    fun terminalKeysEncodesRequiredArray(): Unit =
        runBlocking {
            val seen = mutableListOf<JsonObject>()
            val session = recordingSession(seen)
            try {
                TerminalKeysRpc.keys(session, terminal = "t1", keys = listOf("h", "i", "enter"))
                assertEquals("""{"keys":["h","i","enter"],"terminal":"t1"}""", seen.single().toString())
            } finally {
                session.close()
            }
        }

    @Test
    fun docSetSendsRequiredAnyJsonValue(): Unit =
        runBlocking {
            val seen = mutableListOf<JsonObject>()
            val session = recordingSession(seen)
            try {
                DocSetRpc.set(
                    session,
                    name = "notes",
                    value = buildJsonObject { put("nested", 1) },
                    version = 0uL,
                )
                assertEquals(
                    """{"name":"notes","value":{"nested":1},"version":0}""",
                    seen.single().toString(),
                )
            } finally {
                session.close()
            }
        }

    @Test
    fun rpcDiscoverDecodesAnyJsonDocument(): Unit =
        runBlocking {
            val session = sessionReplying("""{"openrpc":"1.3.2","methods":[]}""", method = "rpc.discover")
            try {
                val document = RpcDiscoverRpc.discover(session)
                assertEquals(
                    "1.3.2",
                    document.jsonObject
                        .getValue("openrpc")
                        .jsonPrimitive.content,
                )
            } finally {
                session.close()
            }
        }

    private suspend fun recordingSession(seen: MutableList<JsonObject>) =
        jp.ydog.herdr.kt.session
            .recordingSession(seen)
}

class DisplayCellRpcTest {
    @Test
    fun terminalRunRejectsInvalidCellLengthsBeforeWritingALine(): Unit =
        runBlocking {
            assertInvalidCellsRejected(framed = false, ::runTerminal)
        }

    @Test
    fun terminalAttachRejectsInvalidCellLengthsBeforeWritingAFrame(): Unit =
        runBlocking {
            assertInvalidCellsRejected(framed = true, ::attachTerminal)
        }

    @Test
    fun terminalRunWritesSuppliedNullAndOmittedCells(): Unit =
        runBlocking {
            assertValidCellsWritten(framed = false, ::runTerminal)
        }

    @Test
    fun terminalAttachWritesSuppliedNullAndOmittedCells(): Unit =
        runBlocking {
            assertValidCellsWritten(framed = true, ::attachTerminal)
        }

    private suspend fun assertInvalidCellsRejected(
        framed: Boolean,
        call: suspend (HerdrSession, Display) -> Unit,
    ) {
        val seen = mutableListOf<JsonObject>()
        val session = displaySession(framed, seen)
        try {
            val sizes = listOf(0, 1, 3)
            val failures =
                sizes.map { size ->
                    val display = Display(cell = OptionalNullable.Value(List(size) { 7u }))
                    runCatching { call(session, display) }.exceptionOrNull()
                }
            assertEquals(emptyList(), seen, "invalid cells must not reach the wire")
            sizes.zip(failures).forEach { (size, failure) ->
                assertIs<IllegalArgumentException>(failure, "cell of length $size must be rejected")
            }
        } finally {
            session.close()
        }
    }

    private suspend fun assertValidCellsWritten(
        framed: Boolean,
        call: suspend (HerdrSession, Display) -> Unit,
    ) {
        val seen = mutableListOf<JsonObject>()
        val session = displaySession(framed, seen)
        try {
            call(session, Display(cell = OptionalNullable.Value(listOf(7u, UInt.MAX_VALUE))))
            call(session, Display(cell = OptionalNullable.Null))
            call(session, Display())
            assertEquals(
                listOf("""{"cell":[7,4294967295]}""", """{"cell":null}""", "{}"),
                seen.map { it.getValue("display").toString() },
            )
        } finally {
            session.close()
        }
    }

    private suspend fun displaySession(
        framed: Boolean,
        seen: MutableList<JsonObject>,
    ): HerdrSession =
        HerdrSession.connect(
            ScriptedTransport { request, frame ->
                val id = request.requestId()
                val method = request.methodName()
                if (method == "hello") return@ScriptedTransport plainResult(id, helloResult(framed = framed))
                seen += request.getValue("params").jsonObject
                assertEquals(framed, frame != null)
                when (method) {
                    "terminal.run" -> {
                        plainResult(id, TERMINAL_BASIC)
                    }

                    "terminal.attach" -> {
                        val result =
                            """{"channel":$id,"terminal":$TERMINAL_BASIC,"resize_notifications":false,"automatic_input":false}"""
                        val response = """{"jsonrpc":"2.0","id":$id,"result":$result}"""
                        BinaryFrameCodec().encode(BinaryFrame(0u, 0u, response.encodeToByteArray()))
                    }

                    else -> {
                        error("unexpected RPC $method")
                    }
                }
            },
            framed = framed,
        )

    private suspend fun runTerminal(
        session: HerdrSession,
        display: Display,
    ) {
        TerminalRunRpc.run(session, display = OptionalNullable.Value(display))
    }

    private suspend fun attachTerminal(
        session: HerdrSession,
        display: Display,
    ) {
        TerminalAttachRpc.attach(session, cols = 80u, rows = 24u, terminal = "t1", display = Optional.Value(display))
    }
}

class NumericDecodeRpcTest {
    private val terminalJson =
        """{"address":"t1","labels":{},"argv":["/bin/sh"],"cwd":"/tmp","state":"live","created_ms":1,""" +
            """"screen":"exact","cols":80,"rows":24,"pid":5,"exit_code":-2,""" +
            """"records":{"a":{"state":"idle","progress":7}},"status":null}"""
    private val terminalJsonWithStringCols =
        """{"address":"t1","labels":{},"argv":["/bin/sh"],"cwd":"/tmp","state":"live","created_ms":1,""" +
            """"screen":"exact","cols":"80","rows":24,"pid":5,"exit_code":-2,""" +
            """"records":{"a":{"state":"idle","progress":7}},"status":null}"""
    private val terminalJsonWithLargeCols =
        """{"address":"t1","labels":{},"argv":["/bin/sh"],"cwd":"/tmp","state":"live","created_ms":1,""" +
            """"screen":"exact","cols":70000,"rows":24,"pid":5,"exit_code":-2,""" +
            """"records":{"a":{"state":"idle","progress":7}},"status":null}"""

    @Test
    fun terminalGetDecodesUnsignedSignedDictionaryAndReferenceFields(): Unit =
        runBlocking {
            val session = sessionReplying(terminalJson, method = "terminal.get")
            try {
                val terminal = TerminalGetRpc.get(session, terminal = "t1")
                assertEquals(80u.toUShort(), terminal.cols)
                assertEquals(24u.toUShort(), terminal.rows)
                assertEquals(OptionalNullable.Value(5u), terminal.pid)
                assertEquals(OptionalNullable.Value(-2), terminal.exitCode)
                assertEquals(OptionalNullable.Null, terminal.status)
                val records = assertIs<Optional.Value<Map<String, Status>>>(terminal.records).value
                assertEquals(OptionalNullable.Value(7u.toUByte()), records.getValue("a").progress)
                assertEquals("idle", records.getValue("a").state)
            } finally {
                session.close()
            }
        }

    @Test
    fun terminalGetRejectsStringNumbersAndOutOfRangeUnsignedValues(): Unit =
        runBlocking {
            val wrongToken = sessionReplying(terminalJsonWithStringCols, method = "terminal.get")
            try {
                assertFailsWith<IllegalArgumentException> { TerminalGetRpc.get(wrongToken, terminal = "t1") }
            } finally {
                wrongToken.close()
            }

            val outOfRange = sessionReplying(terminalJsonWithLargeCols, method = "terminal.get")
            try {
                assertFailsWith<IllegalArgumentException> { TerminalGetRpc.get(outOfRange, terminal = "t1") }
            } finally {
                outOfRange.close()
            }
        }
}

private suspend fun sessionReplying(
    result: String,
    method: String = "machine.list",
): HerdrSession =
    HerdrSession.connect(
        ScriptedTransport { request, _ ->
            val id = request.requestId()
            when (request.methodName()) {
                "hello" -> {
                    plainResult(id, helloResult())
                }

                method -> {
                    val payload =
                        if (method == "machine.list") """{"machines":[$result]}""" else result
                    plainResult(id, payload)
                }

                else -> {
                    error("Unexpected RPC method")
                }
            }
        },
    )
