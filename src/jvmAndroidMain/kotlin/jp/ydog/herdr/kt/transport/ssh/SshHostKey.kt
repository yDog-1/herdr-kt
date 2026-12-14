package jp.ydog.herdr.kt.transport.ssh

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64

/**
 * A server host key: the wire algorithm name and the SSH public key blob, identified by its OpenSSH SHA-256
 * fingerprint.
 *
 * A host key is public data. It is not a credential, so exposing the blob or fingerprint does not expose a secret.
 * Instances are immutable and safe to share.
 */
public class SshHostKey private constructor(
    /** SSH algorithm name embedded in the key blob. */
    public val algorithm: String,
    private val blob: ByteArray,
) {
    /** OpenSSH-style fingerprint, `SHA256:` plus the unpadded Base64 of the SHA-256 digest of the key blob. */
    public val fingerprint: String = fingerprintOf(blob)

    /** Returns a copy of the SSH public key blob. */
    public fun blob(): ByteArray = blob.copyOf()

    internal fun blobContent(): ByteArray = blob

    /** Returns the algorithm and fingerprint, without the full key blob. */
    override fun toString(): String = "$algorithm $fingerprint"

    /** Compares the complete encoded key blobs. */
    override fun equals(other: Any?): Boolean = other is SshHostKey && other.blob.contentEquals(blob)

    /** Hashes the same key bytes used by [equals]. */
    override fun hashCode(): Int = blob.contentHashCode()

    /** Construction from the wire representation of an SSH host key. */
    public companion object {
        /** Parses one SSH public key blob, which is a length-prefixed algorithm name followed by key data. */
        public fun fromBlob(blob: ByteArray): SshHostKey {
            require(blob.size >= ALGORITHM_LENGTH_BYTES) { "Key blob is shorter than its algorithm name length" }
            val length = readUInt32(blob)
            require(length in 1..blob.size - ALGORITHM_LENGTH_BYTES) {
                "Key blob does not hold one complete algorithm name"
            }
            val name = blob.copyOfRange(ALGORITHM_LENGTH_BYTES, ALGORITHM_LENGTH_BYTES + length)
            require(name.all { it in MIN_NAME_BYTE..MAX_NAME_BYTE }) {
                "Key blob algorithm name is not printable ASCII"
            }
            return SshHostKey(String(name, Charsets.US_ASCII), blob.copyOf())
        }

        internal fun fingerprintOf(blob: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(blob)
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
        }

        private fun readUInt32(blob: ByteArray): Int = ByteBuffer.wrap(blob, 0, ALGORITHM_LENGTH_BYTES).int

        private const val ALGORITHM_LENGTH_BYTES = 4
        private const val MIN_NAME_BYTE = 0x21
        private const val MAX_NAME_BYTE = 0x7e
    }
}

/**
 * The endpoint form used by OpenSSH `known_hosts`: a bare host name for port 22, `[host]:port` otherwise.
 */
internal fun knownHostSpec(
    host: String,
    port: Int,
): String = if (port == DEFAULT_SSH_PORT) host else "[$host]:$port"

internal const val DEFAULT_SSH_PORT: Int = 22

/**
 * Stores trusted host keys per endpoint.
 *
 * A store only reports the keys it already has; [SshHostKeyVerification] decides whether an unknown or changed key
 * is acceptable. [record] must persist the key before returning, so a later connection sees it.
 */
public interface SshHostKeyStore {
    /** Returns the keys recorded for [host] and [port]. An empty list means the endpoint is unknown. */
    public fun keys(
        host: String,
        port: Int,
    ): List<SshHostKey>

    /** Records [key] for [host] and [port], replacing a recorded key of the same algorithm only. */
    public fun record(
        host: String,
        port: Int,
        key: SshHostKey,
    )
}

/** A store that keeps host keys in memory only, for the lifetime of this object. */
public class InMemorySshHostKeyStore : SshHostKeyStore {
    private val byEndpoint = mutableMapOf<String, MutableMap<String, SshHostKey>>()

    override fun keys(
        host: String,
        port: Int,
    ): List<SshHostKey> =
        synchronized(byEndpoint) {
            byEndpoint[knownHostSpec(host, port)]?.values?.sortedBy { it.algorithm }.orEmpty()
        }

    override fun record(
        host: String,
        port: Int,
        key: SshHostKey,
    ) {
        synchronized(byEndpoint) {
            byEndpoint.getOrPut(knownHostSpec(host, port)) { mutableMapOf() }[key.algorithm] = key
        }
    }
}
