package jp.ydog.herdr.kt.conformance

internal fun shellQuote(value: String): String = "'${value.replace("'", "'\\''")}'"
