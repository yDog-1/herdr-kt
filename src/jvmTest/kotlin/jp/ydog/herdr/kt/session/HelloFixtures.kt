package jp.ydog.herdr.kt.session

internal fun helloResult(
    framed: Boolean = false,
    features: List<String> = emptyList(),
): String =
    """{"generation":1,"framed":$framed,"version":"0.1.23","core":{"id":"c1","name":"n1"},""" +
        """"methods":[],"features":${features.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }}}"""
