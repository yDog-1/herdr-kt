# S03 payload evidence gate

`payload_report.py` checks compiled typed routes and independent JSON validation. It does not read `jvmCoreTest` results or replace the real-Core report. The gate currently maps only `templates.list` and does not close RPC-02 or establish release conformance.

Run the checks in a checkout that includes the template tests and resource from `fea7131919b3ee11b5a56053e3dce4144bc76036`. Supply fresh `jvmTest` XML from that checkout. The gate reads test outcomes from the XML; it does not verify who ran Gradle or when.

```sh
nix develop --command ./gradlew jvmTest --tests 'jp.ydog.herdr.kt.session.TemplatesPayloadContractTest' --rerun-tasks --no-daemon
nix develop --command python3 scripts/conformance/payload_report.py --results build/test-results/jvmTest > payload-report.json
```

The report reads the method set and SHA-256 pin for Core `schema/hc.openrpc.json` at `d21484342a1431b018f41e753b328ad049983649` from the checked-in schema and `upstream.lock`. `payload-evidence.json` binds each reviewed scope to that schema SHA-256, a fixture SHA-256, and exact JUnit class and test names. A method can pass only if all listed tests pass and the producer validates the reviewed fixture. The gate hashes and validates the same bytes in the same invocation. It does not accept a saved validation report or a pass marker in the mapping.

- `passed`: Full reviewed scope, passing tests, and successful independent validation.
- `partial`: Partial reviewed scope with passing evidence. It does not count as covered.
- `incomplete`: Missing, skipped, or failed tests, or failed fixture proof. The row lists each test outcome and the contract result.
- `unmapped`: No reviewed payload evidence for the method.

The gate writes JSON to stdout. Exit `0` means every pinned method passed. Exit `1` means that at least one method did not pass. The scoped template run returns `1` even when the template row passes. Exit `2` means the pin, mapping, or XML input was invalid. If the schema cannot be verified, the report cannot enumerate its methods.
