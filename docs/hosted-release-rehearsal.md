# Rehearse the exact #259 candidate on GitHub Actions

[#260](https://github.com/yDog-1/herdr-kt/issues/260) adds a push-only rehearsal. Use it first for the reviewed #260 implementation commit and later for the exact head of [PR #259](https://github.com/yDog-1/herdr-kt/pull/259) after an authorized refresh incorporates #260. These are distinct candidates. The original #259 head (`8e278ca5ecf1f329c2c14165724dbeffe1ae2245`) lacks the wrapper. Leave #259, the #257 reservation, and the manual stop in place. This runbook does not itself authorize a push, dispatch, or release.

## Review before any push

1. Keep the #260 PR on `task/07-hosted-release-rehearsal`. The execution ref is separate: `refs/heads/rehearsal/issue-260` in `yDog-1/herdr-kt`.
2. Have the owner or reviewer inspect `.github/workflows/hosted-release-rehearsal.yml` and every workflow and script it calls at the exact commit to be pushed. Confirm that the hosted rehearsal accepts only `push` in `yDog-1/herdr-kt` on the exact execution ref, and that it checks out the event SHA. Review all workflow triggers at that commit, including workflows the push could start directly or indirectly. Stop if any trigger or side effect is unreviewed, or if the rehearsal can sign, publish, or deploy.
3. For #260, use the exact implementation commit from the task branch. For #259, wait until #260 lands and the owner authorizes and completes the refresh. Use the PR API to read its full head SHA and head repository. Confirm that the reviewed #260 changes are present and repeat the review at that SHA. Stop if the head is not from `yDog-1/herdr-kt`, changes after review, or lacks #260. Do not substitute a PR merge commit or the default-branch tip.

## Push the reviewed SHA

Only after the review and owner authorization, check the remote execution ref. If it exists, confirm its tip is an ancestor of the approved SHA. A squash or rebase merge of #260 may leave the #260 proof commit outside the refreshed #259 history. If the tip is not an ancestor or you cannot verify it, stop and ask the owner to handle ref cleanup separately after retaining the first run evidence. If the ref already points to the approved SHA, a no-op push will not start a new run. Look for matching evidence or report that no new run was triggered.

If the ref is absent or can fast-forward, push the full approved SHA directly to that ref. Do not push to the #259 PR branch. Never force-push, including with `--force-with-lease`, or delete and recreate the execution ref to get around a rejection.

```sh
# Authorized execution only. sha is the full reviewed candidate SHA.
git push https://github.com/yDog-1/herdr-kt.git "$sha:refs/heads/rehearsal/issue-260"
```

## Verify the run and attempt

1. In the Actions REST API for `repos/yDog-1/herdr-kt`, identify the workflow by `.github/workflows/hosted-release-rehearsal.yml`, not its display name. List runs via `GET /actions/workflows/hosted-release-rehearsal.yml/runs` with `event=push`, `branch=rehearsal/issue-260`, and `head_sha=<sha>`. Check that the run belongs to the reviewed workflow path and the intended push. Verify `event`, `head_branch`, `head_sha`, and `head_repository.full_name` in the response. Confirm the exact full ref and checkout SHA in the logs.
2. Record the run ID and `run_attempt`. Read `GET /actions/runs/<run-id>/attempts/<attempt>` and `GET /actions/runs/<run-id>/attempts/<attempt>/jobs`. Require all mandatory jobs to appear in that attempt and inspect their logs, not just the run summary. To repeat a run, use **Re-run all jobs**; a partial rerun can reuse earlier job outputs. Record the mandatory pinned-Core JVM gate separately from the JVM job's conformance aggregate. The gate can pass while the job fails because the aggregate is incomplete. Record SSH, JVM distribution (license audit, Dokka and temporary local Maven consumer), packaged Android consumer, and source SDK Android SSH separately. Android requires writable KVM access, the hosted SDK tools and accepted licenses, the API 36 packages and working emulator, executable `/usr/sbin/sshd`, and an existing `/run/sshd`. A missing prerequisite is a blocker; do not use elevation, substitute a different runner, or skip the check. A hosted emulator is not a physical device.
3. List artifacts via `GET /actions/runs/<run-id>/artifacts`. Verify that the matching attempt's logs and artifact list agree on `rehearsal-conformance-<sha>-<attempt>` and `rehearsal-report-<sha>-<attempt>`. Download both and inspect their contents for complete evidence for the approved SHA and attempt. Do not borrow artifacts or test results from another run or attempt.
4. Record the full SHA, exact attempt link (`https://github.com/yDog-1/herdr-kt/actions/runs/<run-id>/attempts/<attempt>`), result, and artifact IDs or blocker in the corresponding PR. If there is no matching run, say so and record the REST query. Treat missing, mismatched, skipped, failed, or inconclusive evidence as nonpassing. The rehearsal is evidence only for that SHA, attempt, and the checks that actually ran. It is not release certification.

## Keep manual verification separate

The rehearsal supplies the push SHA as provenance, not a manual `expected_sha` input. It runs the existing `stable_report.py` and preserves its nonzero result for an incomplete report. The rehearsal tests push provenance; it does not run the manual input path. Keep #32's stable acceptance incomplete and leave #259 unmerged until its refreshed exact-HEAD evidence and independent approval are verified against its existing criteria.

For real manual verification, wait until `release-verification.yml` is present on the default branch and the owner authorizes the separate run. Select the authorized candidate ref in that workflow and enter its full reviewed SHA in `expected_sha`. Verify that the run event is `workflow_dispatch` and that the input, run SHA, checkout and report all identify the same commit. Review the same-run job results and artifacts against the existing release verification criteria. Do not dispatch now or substitute a rehearsal push for that run.
