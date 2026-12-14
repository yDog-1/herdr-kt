package example.consumer

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import jp.ydog.herdr.kt.protocol.JsonLineCodec

class ReleaseInstrumentation : Instrumentation() {
    private lateinit var arguments: Bundle

    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        this.arguments = arguments
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            val codec = JsonLineCodec()
            val message = "{\"jsonrpc\":\"2.0\"}"
            val expected = if (arguments.getString("negative") == "true") "wrong" else message
            check(codec.feed(codec.encode(message)).message == expected) { "decoded message mismatch" }
            result.putString("result", "MAVEN_ANDROID_PASS")
            finish(Activity.RESULT_OK, result)
        } catch (failure: Throwable) {
            result.putString("failure", failure.stackTraceToString())
            finish(Activity.RESULT_CANCELED, result)
        }
    }
}
