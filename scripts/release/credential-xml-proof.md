# Synthetic SSH JUnit XML guard

This test-only guard covers part of the `credential-logs` gap in `security-reliability-matrix.json`. The release workflow runs it before uploading JVM unit XML and requires it to pass. The credential gap remains open. The applicable local requirement is `docs/spec/security.md`, which prohibits credential disclosure in logs and artifacts. This is SDK-specific defensive evidence, not an upstream conformance test.

Run the SSH unit suite and guard the XML tree from that same run. Remove or isolate older reports first; the guard cannot establish report freshness or artifact upload identity itself.

```sh
./gradlew cleanJvmTest jvmTest --tests '*SshExecTransportTest*'
python3 scripts/release/credential_xml_guard.py build/test-results/jvmTest
SSH_XML_TREE=build/test-results/jvmTest python3 -m unittest discover -s scripts/release -p test_credential_xml_guard.py -v
```

The guard requires four named SSH test cases to pass and scans XML files in the explicitly supplied tree for four fixed synthetic password and passphrase inputs from `SshExecTransportTest`. It checks raw XML and decoded XML text and attributes. It does not print markers, file names, or report contents. Its tests inject each marker into a copy of an actual emitted XML report and require rejection without echoing the marker. The runner must guard the exact tree that will be uploaded, after the test run and before upload. Do not supply a user's files or unrelated artifacts.

The required existing tests separately exercise JSch logs, exceptions, an encrypted key passphrase and known_hosts persistence with an in-process loopback SSH server. The XML guard only checks the four known literal inputs, not generated private key material or the random password used in one test. It does not observe SDK logs outside the existing captured JSch logger, other CI artifacts, private home or temp folders, arbitrary sinks, or transient writes. A passing guard is not joint proof of all credential containment or a replacement for sandbox persistence evidence.

Local evidence at base `3c45deb7f55551d6e1220127dfbfec07ff93b9ea`: the first guard unit run failed because the guard did not yet exist; after implementation the fixture tests passed. With JDK 17, `./gradlew jvmTest --tests '*SshExecTransportTest*' --rerun-tasks` passed and the guard accepted its emitted XML. The actual-report mutation test rejected every designated injected marker without printing it. No hosted job or uploaded artifact was checked by this change.
