import jp.ydog.herdr.kt.protocol.JsonLineCodec

fun sample(): String {
    val codec = JsonLineCodec()
    val message = "{\"jsonrpc\":\"2.0\"}"
    check(codec.feed(codec.encode(message)).message == message)
    return message
}
