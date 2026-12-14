package jp.ydog.herdr.kt.transport.ssh

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * An OpenSSH `known_hosts` file used as a [SshHostKeyStore].
 *
 * Reading supports plain host names, `[host]:port` entries, comma-separated patterns, `*` and `?` wildcards,
 * negated `!` patterns, and `|1|` hashed host names. Lines with `@cert-authority` or `@revoked` markers are ignored
 * because certificate and revocation policy is outside this SDK.
 *
 * [record] writes an entry for the endpoint and removes a plain or `|1|` hashed line for the same endpoint and key
 * algorithm, so a replaced key stops being trusted after a reload. A replaced hashed line is written back hashed with
 * a new salt, so hashed host names stay private. Wildcard lines and marker lines are copied through unchanged,
 * because one wildcard line may cover endpoints this record does not own. The file is replaced through a temporary
 * file in the same directory.
 *
 * Instances synchronize their own reads and writes. Two instances or two processes editing the same file at once
 * are not synchronized; callers that share a file must serialize their own writes.
 */
public class KnownHostsFile private constructor(
    /** File read on open and replaced when a key is recorded. */
    public val path: Path,
) : SshHostKeyStore {
    private val lock = Any()
    private val rawLines = mutableListOf<String>()
    private val entries = mutableListOf<Entry>()

    override fun keys(
        host: String,
        port: Int,
    ): List<SshHostKey> {
        val spec = knownHostSpec(host, port)
        return synchronized(lock) { entries.filter { it.matches(spec) }.map { it.key } }
    }

    override fun record(
        host: String,
        port: Int,
        key: SshHostKey,
    ) {
        val spec = knownHostSpec(host, port)
        synchronized(lock) {
            refresh()
            val wasHashed = rawLines.any { line -> lineIsHashedFor(line, spec, key.algorithm) }
            rawLines.removeAll { linesReplacedBy(it, spec, key.algorithm) }
            rawLines += encodedLine(spec, key, wasHashed)
            entries.clear()
            rawLines.forEach { line -> parse(line)?.let { entries += it } }
            persist()
        }
    }

    private fun linesReplacedBy(
        line: String,
        spec: String,
        algorithm: String,
    ): Boolean {
        val entry = parse(line)
        return entry != null &&
            entry.key.algorithm == algorithm &&
            (entry.patterns == listOf(spec) || hashedEntryMatches(entry, spec))
    }

    private fun lineIsHashedFor(
        line: String,
        spec: String,
        algorithm: String,
    ): Boolean {
        val entry = parse(line)
        return entry != null && entry.key.algorithm == algorithm && hashedEntryMatches(entry, spec)
    }

    private fun hashedEntryMatches(
        entry: Entry,
        spec: String,
    ): Boolean {
        val pattern = entry.patterns.singleOrNull() ?: return false
        return pattern.startsWith(HASHED_PREFIX) && matchesHashed(pattern, spec)
    }

    private fun persist() {
        val target = writeTarget()
        val directory = target.toAbsolutePath().parent
        if (directory != null && !Files.isDirectory(directory)) {
            Files.createDirectories(directory)
            restrict(directory, DIRECTORY_PERMISSIONS)
        }
        val previousPermissions = existingPermissions(target)
        val temporary = Files.createTempFile(directory, ".known_hosts", ".tmp")
        try {
            Files.write(temporary, (rawLines + "").joinToString("\n").toByteArray(Charsets.UTF_8))
            restrict(temporary, previousPermissions ?: FILE_PERMISSIONS)
            moveIntoPlace(temporary, target)
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    /** Rewriting replaces a symlink's target, not the link itself. */
    private fun writeTarget(): Path = if (Files.isSymbolicLink(path)) path.toRealPath() else path

    private fun moveIntoPlace(
        temporary: Path,
        target: Path,
    ) {
        try {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun existingPermissions(target: Path): Set<PosixFilePermission>? =
        runCatching {
            if (target.fileSystem.supportedFileAttributeViews().contains("posix") && Files.exists(target)) {
                Files.getPosixFilePermissions(target)
            } else {
                null
            }
        }.getOrNull()

    private fun read() {
        refresh()
        rawLines.forEach { line -> parse(line)?.let { entries += it } }
    }

    /** Re-reads the file so [record] does not discard lines another program added since [load]. */
    private fun refresh() {
        rawLines.clear()
        if (Files.exists(path)) rawLines += Files.readAllLines(path)
    }

    private class Entry(
        val patterns: List<String>,
        val key: SshHostKey,
    ) {
        fun matches(spec: String): Boolean {
            var positive = false
            for (pattern in patterns) {
                val negated = pattern.startsWith(NEGATION)
                val body = if (negated) pattern.substring(NEGATION.length) else pattern
                if (!matchesPattern(body, spec)) continue
                if (negated) return false
                positive = true
            }
            return positive
        }
    }

    /** Opens a store backed by an OpenSSH `known_hosts` file. */
    public companion object {
        /**
         * Reads [path], or starts empty when the file does not exist.
         *
         * Throws [java.io.IOException] when the file exists and cannot be read.
         */
        public fun load(path: Path): KnownHostsFile =
            KnownHostsFile(path).apply {
                if (Files.exists(path)) read()
            }

        private fun encodedLine(
            spec: String,
            key: SshHostKey,
            hashed: Boolean,
        ): String {
            val encodedKey = Base64.getEncoder().encodeToString(key.blobContent())
            if (!hashed) return "$spec ${key.algorithm} $encodedKey"
            val salt = ByteArray(HASH_SALT_BYTES).also { SecureRandom().nextBytes(it) }
            val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(salt, "HmacSHA1")) }
            val digest = mac.doFinal(spec.toByteArray(Charsets.UTF_8))
            val hashedHost = "|1|" + base64(salt) + "|" + base64(digest)
            return "$hashedHost ${key.algorithm} $encodedKey"
        }

        private fun base64(bytes: ByteArray): String = Base64.getEncoder().withoutPadding().encodeToString(bytes)

        private fun parse(line: String): Entry? {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(MARKER)) return null
            val fields = trimmed.split(WHITESPACE)
            return if (fields.size < REQUIRED_FIELDS) null else entryOf(fields)
        }

        private fun entryOf(fields: List<String>): Entry? {
            val key = keyOf(fields) ?: return null
            val patterns = fields[0].split(PATTERN_SEPARATOR).filter { it.isNotEmpty() }
            return if (patterns.isEmpty() || key.algorithm != fields[ALGORITHM_FIELD_INDEX]) {
                null
            } else {
                Entry(patterns, key)
            }
        }

        private fun keyOf(fields: List<String>): SshHostKey? =
            runCatching { Base64.getDecoder().decode(fields[KEY_FIELD_INDEX]) }
                .getOrNull()
                ?.let { decoded -> runCatching { SshHostKey.fromBlob(decoded) }.getOrNull() }

        private fun matchesPattern(
            pattern: String,
            spec: String,
        ): Boolean =
            if (pattern.startsWith(HASHED_PREFIX)) {
                matchesHashed(pattern, spec)
            } else {
                matchesGlob(pattern.lowercase(), spec.lowercase())
            }

        private fun matchesHashed(
            pattern: String,
            spec: String,
        ): Boolean {
            val parts = pattern.split('|')
            val salt = parts.takeIf { it.size == HASHED_FIELD_COUNT }?.let { fromBase64(it[HASHED_SALT_INDEX]) }
            val expected = parts.takeIf { it.size == HASHED_FIELD_COUNT }?.let { fromBase64(it[HASHED_DIGEST_INDEX]) }
            return if (salt == null || expected == null) {
                false
            } else {
                val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(salt, "HmacSHA1")) }
                MessageDigest.isEqual(mac.doFinal(spec.toByteArray(Charsets.UTF_8)), expected)
            }
        }

        private fun fromBase64(text: String): ByteArray? = runCatching { Base64.getDecoder().decode(text) }.getOrNull()

        private fun matchesGlob(
            pattern: String,
            spec: String,
        ): Boolean {
            var patternIndex = 0
            var specIndex = 0
            var starIndex = -1
            var resumeSpecIndex = 0
            while (specIndex < spec.length) {
                when {
                    patternIndex < pattern.length &&
                        (pattern[patternIndex] == '?' || pattern[patternIndex] == spec[specIndex]) -> {
                        patternIndex++
                        specIndex++
                    }

                    patternIndex < pattern.length && pattern[patternIndex] == '*' -> {
                        starIndex = patternIndex
                        patternIndex++
                        resumeSpecIndex = specIndex
                    }

                    starIndex >= 0 -> {
                        patternIndex = starIndex + 1
                        resumeSpecIndex++
                        specIndex = resumeSpecIndex
                    }

                    else -> {
                        return false
                    }
                }
            }
            while (patternIndex < pattern.length && pattern[patternIndex] == '*') patternIndex++
            return patternIndex == pattern.length
        }

        private fun restrict(
            path: Path,
            permissions: Set<PosixFilePermission>,
        ) {
            runCatching {
                if (path.fileSystem.supportedFileAttributeViews().contains("posix")) {
                    Files.setPosixFilePermissions(path, permissions)
                }
            }
        }

        private const val REQUIRED_FIELDS = 3
        private const val KEY_FIELD_INDEX = 2
        private const val HASHED_FIELD_COUNT = 4
        private const val HASHED_SALT_INDEX = 2
        private const val HASHED_DIGEST_INDEX = 3
        private const val ALGORITHM_FIELD_INDEX = 1
        private const val NEGATION = "!"
        private const val HASHED_PREFIX = "|1|"
        private const val HASH_SALT_BYTES = 20
        private const val MARKER = "@"
        private const val PATTERN_SEPARATOR = ','
        private val WHITESPACE = Regex("\\s+")
        private val FILE_PERMISSIONS =
            setOf(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
            )
        private val DIRECTORY_PERMISSIONS =
            setOf(
                PosixFilePermission.OWNER_READ,
                PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE,
            )
    }
}
