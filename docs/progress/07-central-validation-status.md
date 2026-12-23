# POST-1 evidence: Central validation polling

This is a release reliability change for [POST-1](07-release-roadmap.md#post-1-build-the-release-cicd-pipeline-after-the-first-0x-publication). It does not change the SDK or the Core pin.

## `v0.2.0` incident

[Release run 51325511751, attempt 1](https://github.com/yDog-1/herdr-kt/actions/runs/51325511751/job/158566815628) ran at `69a94863c1f03ea88cc5f0071539a3c62bfa53c4`. CI, the candidate checks, signing, and staging passed. At 12:11:16 UTC on 2026-12-23, the first `wait-validated` status lookup failed with `Portal reported deployment errors`. The script had already checked the returned ID and name. The same message covered an explicit `FAILED` state, a non-object `errors` field, and a nonempty `errors` object. The workflow did not retain the response, so the triggering case is unknown. Automated promotion and GitHub Release creation did not run.

The owner later saw `VALIDATED` with no errors for `bd1fb3c7-8e32-47a2-87b8-5c981eb076a4` and promoted that deployment in Portal without uploading again. A read-only `verify-public` run matched all 16 public payloads and their detached signatures against the signed ZIP in [artifact 17661236824](https://github.com/yDog-1/herdr-kt/actions/runs/51325511751/artifacts/17661236824). The ZIP SHA-256 `90c9bb8d5d118853c5e6f6640c9ce5399748b57c9fe027ca97c69eb4bb5c5e35` also matched the [deployment record](https://github.com/yDog-1/herdr-kt/actions/runs/51325511751/artifacts/17661037398).

To repeat the read-only check, extract `central.zip` from the signed artifact and run this command from the repository root:

```sh
python3 scripts/release/central-publisher.py verify-public 0.2.0 central.zip \
  90c9bb8d5d118853c5e6f6640c9ce5399748b57c9fe027ca97c69eb4bb5c5e35
```

## Regression coverage

[Sonatype's status API](https://central.sonatype.org/publish/publish-portal-api/#verify-status-of-the-deployment) defines `PENDING` and `VALIDATING` as in-progress states. Its [OpenAPI response schema](https://central.sonatype.com/api-doc#/publishing/getDeploymentStatus) does not specify the shape of `errors`. During `wait-validated`, a matching in-progress deployment with allowed coordinates can keep polling despite unexpected diagnostics. It cannot pass the validation gate until Central returns `VALIDATED` with the expected coordinates and no errors. The fresh promotion check stays strict. The poll deadline and the single upload and promotion requests are unchanged.

- [x] Verify the validation change locally. `python3 -m unittest discover -s scripts/release/tests -p test_central_publisher.py -v` passed all 24 tests. Before the fix, the synthetic in-progress response test stopped after the first lookup with the same generic error as the release run. The fixtures test possible responses. They do not reconstruct the production response.
- [ ] Confirm the publisher suite runs in the required hosted `build` check. The CI workflow now runs it without Portal credentials.
