# Launch into an existing Herdr App Space (#226)

- [x] **APP-226-01** Audit the pinned releases and newer upstream source for a supported operation that rejects invalid placements before spawn.
  - The [decision record](../decisions/herdr-app-existing-space-launch.md) lists the audited revisions and reproduces a stale launch on pinned Core.
- [ ] **APP-226-02** Confirm an upstream placement operation and its capability and concurrency contract.
  - Blocked. No audited revision provides the required guarantee. Track [herdr-app #1800](https://github.com/herdrdev/herdr-app/issues/1800) for external document writes, not as evidence of atomic placement.
- [ ] **APP-226-03** Verify the supported operation on a disposable Core with a second client.
  - A valid launch creates exactly one terminal in the selected existing Space at the requested working directory, without unrelated layout changes.
  - An absent Space or a concurrent edit that invalidates placement creates no terminal and does not recreate the Space. Check both inventory and layout.
- [ ] **APP-226-04** Add a typed SDK API and test the observed outcomes.
  - Detect the placement capability before launching.
  - Distinguish a confirmed launch, an explicit stale-target rejection, an unsupported server, and an unknown outcome after a lost reply. Send no launch request on an unsupported server, and never replay an ambiguous launch.
