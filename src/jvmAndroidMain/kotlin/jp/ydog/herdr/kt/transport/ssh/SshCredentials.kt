package jp.ydog.herdr.kt.transport.ssh

import java.nio.file.Path
import java.util.Collections

/**
 * How the transport authenticates to the SSH server.
 *
 * Credentials are material the SDK does not log, print in exceptions, or persist. Supplied functions are called
 * during connection setup only, on the thread that performs the SSH handshake.
 */
public sealed interface SshCredentials {
    /**
     * Public key authentication with private key files in OpenSSH or PKCS#8 PEM form.
     *
     * [passphrase] is called once per key file before that key is loaded, encrypted or not. Each call returns a
     * byte array that the caller may reuse; the transport does not retain it. The function must not block on user
     * input.
     */
    public class KeyFiles(
        privateKeyPaths: List<Path>,
        /** Optional passphrase supplier invoked before loading each key. */
        public val passphrase: (() -> ByteArray)? = null,
    ) : SshCredentials {
        /** Immutable list of private key paths tried in order. */
        public val privateKeyPaths: List<Path> = Collections.unmodifiableList(ArrayList(privateKeyPaths))

        init {
            require(this.privateKeyPaths.isNotEmpty()) { "At least one private key path is required" }
        }

        /** Reports the number of keys without exposing their paths or passphrases. */
        override fun toString(): String = "SshCredentials.KeyFiles(${privateKeyPaths.size} key files)"
    }

    /**
     * Password authentication. [password] is called during connection setup only and must not block on user input.
     * The transport zeroes the returned array after use, so return a fresh copy on each call.
     */
    public class Password(
        private val password: () -> CharArray,
    ) : SshCredentials {
        internal fun secret(): CharArray = password()

        /** Reports the credential type without invoking the password supplier. */
        override fun toString(): String = "SshCredentials.Password"
    }
}

/** What the transport does when the server presents a host key that the store does not have. */
public enum class UnknownHostKeyPolicy {
    /** Reject the connection. The default. */
    REJECT,

    /**
     * Record the key in the store and accept this connection, as OpenSSH first use does.
     *
     * A later connection to the same endpoint with a different key for that algorithm is still rejected.
     */
    REGISTER_ON_FIRST_USE,
}

/**
 * Host key verification settings for one connection.
 *
 * A key that the [store] already holds is accepted. A key of an algorithm the store has for the endpoint with
 * different content is rejected as changed, whatever [unknownKeyPolicy] says. [unknownKeyPolicy] applies only to an
 * endpoint and algorithm the store does not know.
 */
public class SshHostKeyVerification(
    /** Source of trusted keys and destination for keys registered on first use. */
    public val store: SshHostKeyStore,
    /** Policy for an endpoint and key algorithm with no stored key. */
    public val unknownKeyPolicy: UnknownHostKeyPolicy = UnknownHostKeyPolicy.REJECT,
)
