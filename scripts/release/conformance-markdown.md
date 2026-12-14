# Conformance Markdown summary

`conformance_reports.py` writes `build/release-conformance/summary.md` beside the JSON reports. It lists non-passing IDs from the pinned schema and official inventory, or the wire evidence inventory. Passing and reviewed-exclusion IDs remain in the linked JSON. Evidence results can put an ID in more than one group. A row status is a reporter's claim, not a validated release pass. The report-level status and process exit remain authoritative.

The summary contains no reporter error text or evidence payload. IDs are escaped for display. A missing reporter or malformed output leaves its expected IDs missing. It does not turn an incomplete report into a pass.

## Verification scope

The release reporter was run against the paired, unmodified `core-xml` and `unit-xml` artifacts from the independent checkout at SDK commit `c1f195f6ff44478e52c8e711f4edf70d096f5b13`, tree `895a721f061ce53d3926b4c477763d616d03171f`. The artifact checksum-list SHA-256 was `91ad724f3ff92da1004d925734d042a7a463447a732ec1d8ddfb92806eb2bd85`. The pinned Core commit was `d21484342a1431b018f41e753b328ad049983649` (S03 `schema/hc.openrpc.json`, S05 `schema/README.md`).

```sh
python3 scripts/release/conformance_reports.py \
  --core-results /tmp/herdr-jvm-verify-c1f195f.D1eDUzHJ/core-xml \
  --unit-results /tmp/herdr-jvm-verify-c1f195f.D1eDUzHJ/unit-xml
python3 -m unittest scripts.release.test_conformance_reports
```

The reporter exited 1 and produced an incomplete summary with partial and missing evidence. This run verifies rendering of scoped existing artifacts, not current-head conformance, all release gates, or an all-green release. The temporary artifact paths are local to this verification run.
