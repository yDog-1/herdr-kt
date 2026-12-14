package jp.ydog.herdr.kt.session

import jp.ydog.herdr.kt.rpc.generated.OptionalNullable
import jp.ydog.herdr.kt.rpc.generated.TerminalWaitRpc
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class WaitResultContractTest {
    @Test
    fun decodesRecursiveResultsAndPinnedJsonNames() =
        runBlocking {
            val result =
                waitResult(
                    """{"terminal":"parent","ended":true,"reason":"children","turn":2,"children":[""" +
                        """{"terminal":"child","ended":true,"reason":"exit","turn":3,"children":[],""" +
                        """"exit_code":7,"from":null}]}""",
                )
            assertEquals("parent", result.terminal)
            assertEquals(2uL, result.turn)
            val child = result.children.single()
            assertEquals("child", child.terminal)
            assertEquals(3uL, child.turn)
            assertEquals(OptionalNullable.Value(7), child.exitCode)
            assertEquals(OptionalNullable.Null, child.from)
            assertEquals(OptionalNullable.Omitted, child.signal)
            assertEquals(emptyList(), child.children)
        }

    @Test
    fun rejectsMissingOrWrongTypedNestedRequiredField() =
        runBlocking {
            for (child in listOf(
                """{"ended":true,"reason":"exit","turn":3,"children":[]}""",
                """{"terminal":"child","ended":true,"reason":"exit","turn":"bad","children":[]}""",
            )) {
                assertFails {
                    waitResult(
                        """{"terminal":"parent","ended":true,"reason":"children","turn":2,"children":[$child]}""",
                    )
                }
            }
        }

    private suspend fun waitResult(result: String) =
        HerdrSession
            .connect(
                ScriptedTransport { request, _ ->
                    if (request.methodName() == "hello") {
                        plainResult(
                            request.requestId(),
                            """{"generation":1,"framed":false,"version":"0.1.23","core":{"id":"id","name":"name"},""" +
                                """"methods":[],"features":[]}""",
                        )
                    } else {
                        plainResult(request.requestId(), result)
                    }
                },
            ).let { session ->
                try {
                    TerminalWaitRpc.wait(session)
                } finally {
                    session.close()
                }
            }
}
