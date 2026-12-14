# SSH credential scratch persistence

`jp.ydog.herdr.kt.transport.ssh.SshScratchPersistenceTest.credentialsDoNotPersistInIsolatedHomeOrTemp` runs the SDK against an embedded loopback SSH server in a separate JVM. The child starts with test-owned `HOME`, `user.home`, and `java.io.tmpdir`. It checks password rejection, encrypted-key acceptance, and wrong-passphrase rejection. The server observes the password attempt and the successful key session returns a byte.

The child scans regular files under the two scratch directories before and after the cases. It checks synthetic password and passphrase bytes, the generated encrypted key file, and a line of that file. Positive controls put each marker in each directory and confirm detection. The intentional key input and server files are outside the scanned directories. The check does not observe deleted or transient files, other encodings, other paths, or arbitrary credentials.

Run the green test and the injected-leak red test with a JDK 17 toolchain:

```sh
./gradlew jvmTest --tests '*SshScratchPersistenceTest*' --rerun-tasks
HERDR_TEST_INJECT_SCRATCH_LEAK=1 ./gradlew jvmTest --tests '*SshScratchPersistenceTest*' --rerun-tasks
```

The red test must fail with `synthetic credential persisted in scratch`. Run `./gradlew check` for the ordinary gate. On the task branch, the injected test failed with that message and `check` passed with PyYAML available. The isolated child output is suppressed on failure to avoid publishing credential material.
