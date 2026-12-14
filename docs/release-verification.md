# Run hosted release verification

Use the `release-check/**` branch namespace to verify an exact commit before
GitHub registers manual dispatch on the default branch. This runs verification
only. It does not merge the candidate, tag a release, or publish Maven packages.

1. In `yDog-1/herdr-kt`, restrict creation and changes to `release-check/**`
   branches to trusted release operators using a branch ruleset. Do not open a
   pull request from the verification branch. The workflow runs the code and
   workflow definition in the candidate, so review both before pushing.
2. Select the full commit SHA of the candidate that contains
   `.github/workflows/release-verification.yml` with the push trigger. Confirm
   `origin` points to `yDog-1/herdr-kt`. Use a new branch name for each candidate
   and do not reuse or force-push it. Run
   `git push origin <sha>:refs/heads/release-check/<date-or-unique>`, replacing
   `<sha>` with the full SHA and `<date-or-unique>` with an unused suffix.
3. In GitHub Actions, open **Release verification** for that branch and confirm
   that the run's commit is the selected SHA. Download `release-evidence` and
   `conformance-evidence` and record the run URL and SHA together. The aggregate
   report must pass before claiming release readiness. An incomplete report, a
   failed job, or a missing required report is not a pass.

GitHub [selects the workflow and commit from the push event][workflow-selection],
not from the latest branch tip when a job starts. Tag pushes and ordinary branch
pushes do not select this workflow. Fork pushes and
branch deletions cannot start the release jobs. The workflow requests read-only
repository access, has no custom secrets, and uploads reports only. The Android
SSH archive and license audit revisions are checked against `upstream.lock`
without changing the standalone Android device script.

After `workflow_dispatch` is registered on the default branch, manual dispatch
still requires `expected_sha` to be the full SHA of the dispatched ref.

## Check the workflow locally

From the repository root, run these checks without pushing:

```sh
actionlint
gh actions-lock --verify-local
gh actions-lock --verify
python3 -m venv .venv
.venv/bin/python -m pip install pyyaml==6.0.4
.venv/bin/python scripts/release/check_workflow.py
```

The fixture checks the trigger and job graph, executes the candidate step against
local Git `HEAD`, and checks the Android archive and license audit pins. It does
not run GitHub-hosted jobs or establish release readiness.

[workflow-selection]: https://docs.github.com/en/actions/concepts/workflows-and-actions/workflows
