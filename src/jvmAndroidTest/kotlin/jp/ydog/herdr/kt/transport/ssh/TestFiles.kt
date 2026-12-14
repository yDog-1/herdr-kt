package jp.ydog.herdr.kt.transport.ssh

import java.nio.file.Files
import java.nio.file.Path

/** Reads [path] as UTF-8 using only APIs the Android host test classpath provides. */
internal fun readUtf8(path: Path): String = Files.readAllBytes(path).decodeToString()
