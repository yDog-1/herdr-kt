# Phase 6. Full verification

Read the [conformance gates](../spec/conformance.md#coverage-and-reporting) and [CI requirements](../spec/ci.md).

- [ ] **VERIFY-01** Reconcile the expected and passing real-server RPC sets. Verify all typed bindings and parameter and result contracts.
  - The [RPC evidence ledger](../conformance/report-blocker.md) reconciles audited typed assertions with pinned-Core JUnit results. Mandatory typed lifecycle, channel, file-read, and filtered-event assertions add partial evidence, but no method is fully reviewed. Complete the remaining method and behavior audit, callable binding checks, and parameter and result contract checks before closing this item.
- [ ] **VERIFY-02** Verify every applicable frame, event, capability, and stream transition. Check that all class A and B official tests pass and that class C exclusions leave no SDK coverage gap.
- [ ] **VERIFY-03** Run the compatibility matrix, security checks, and regressions. Publish coverage and test reports with zero mandatory failures, missing cases, or skips.
