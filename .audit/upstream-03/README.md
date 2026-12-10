# UPSTREAM-03 license and NOTICE audit

Retrieved 2026-12-10 UTC from the pinned GitHub commits in `upstream.lock`. Run `verify-license-audit.sh` from any directory to recheck both root licenses and the repository trees.

## Pinned Core v0.1.23

- Commit: `d21484342a1431b018f41e753b328ad049983649`.
- [`LICENSE`](https://github.com/herdrdev/herdr-core/blob/d21484342a1431b018f41e753b328ad049983649/LICENSE), Git blob `261eeb9e9f8b2b4b0d119366dda99c6fd7d35c64`, SHA-256 `c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4`. The file is Apache License 2.0.
- The recursive Git tree at this commit has a root `LICENSE` and no root `NOTICE`. The tree inventory found no `NOTICE`, `COPYING`, `COPYRIGHT`, or additional license file.
- The pinned OpenRPC schema is redistributed at `schema/hc.openrpc.json`, SHA-256 `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`, as recorded in `upstream.lock`. Preserve the Apache-2.0 license with redistributed schema or derived code. The upstream license file contains the Apache terms and standard placeholder appendix, but no filled-in project copyright line.

## Pinned Herdr App v0.1.21

- Commit: `4e6c8b3b3a146925aeae9069d4c06d328c2c44a1`.
- [`LICENSE`](https://github.com/herdrdev/herdr-app/blob/4e6c8b3b3a146925aeae9069d4c06d328c2c44a1/LICENSE), Git blob `261eeb9e9f8b2b4b0d119366dda99c6fd7d35c64`, SHA-256 `c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4`. It is byte-identical to Core's Apache License 2.0 file. The workspace manifest declares `Apache-2.0`.
- The recursive Git tree at this commit has a root `LICENSE` and no root `NOTICE`.
- The pinned App tree also contains these vendor licenses. They are not part of the Core contract, and the SDK currently has no App implementation code or dependency. If any corresponding vendor code is copied or redistributed, retain its own license and attribution.
  - `vendor/quickjs-jit-runtime/LICENSE`, MIT, SHA-256 `976ad3d07927343ab99b31510625acba89eac8e0e517c712925620ddeda91b70`.
  - `vendor/xim-ctext/LICENSE`, MIT, SHA-256 `efa1224931b98468f5005f77285457f8d2eab0a77a15941aa10abbab1ae9a74e`.
  - `vendor/zed-xim/LICENSE`, MIT, SHA-256 `efa1224931b98468f5005f77285457f8d2eab0a77a15941aa10abbab1ae9a74e`.
- No App `NOTICE` exists at the root of the pinned tree. The audit found no `NOTICE`, `COPYING`, or `COPYRIGHT` file in the tree.

## Redistribution requirements and unresolved approval

For any Core or App code, test, or schema that the SDK redistributes or adapts under Apache-2.0, include a copy of the Apache license, retain applicable copyright, patent, trademark, and attribution notices, and mark modified source files prominently. Include upstream NOTICE material if a future pinned revision adds one. Apache-2.0 permits an additional license for the SDK as a whole only if use, reproduction, and distribution of the Apache work still comply with its conditions.

The repository's current `LICENSE` grants MIT terms. `docs/spec/release.md` proposes Apache-2.0 for the SDK and requires project-owner approval before finalizing it. No approval evidence was found or supplied for this task. Do not infer approval from the current MIT file or the upstream Apache license. Leave the SDK license decision and UPSTREAM-03 incomplete until the project owner approves a license. No license file was changed.

## Evidence and limits

- `source/herdr-core-LICENSE.txt` preserves the pinned Core license text.
- `source/herdr-app-vendor-*-LICENSE.txt` preserve the three App vendor license texts.
- `verify-license-audit.sh` checks the pinned root license hashes and confirms the expected tree paths and root NOTICE absence using the GitHub API.
- Current Gradle version catalog lists plugins only and no SDK dependencies. Future dependency additions need a separate license compatibility review.
- The tree audit covers license-related filenames and repository-level notices. It is not a file-by-file copyright scan, and it does not claim that every future source file is free of separate terms.
