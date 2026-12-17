# `0.1.0-alpha.2` preview publication

Maven Central published `0.1.0-alpha.2` from SDK commit [`77a192275c7ade64531e94554007de74950b2041`](https://github.com/yDog-1/herdr-kt/commit/77a192275c7ade64531e94554007de74950b2041). It includes the [caller-resolved SSH API](https://github.com/yDog-1/herdr-kt/pull/193) tracked in [#191](https://github.com/yDog-1/herdr-kt/issues/191).

## Candidate and public artifacts

| Evidence | Exact value |
| --- | --- |
| Release workflow | [Run 49923464629](https://github.com/yDog-1/herdr-kt/actions/runs/49923464629), attempt 1 |
| Workflow artifact IDs | Unsigned candidate `17057747151`, signed preview `17057741908`, deployment record `17056638148` |
| Central deployment | `4264876f-f824-4af3-b987-a8fb5d8693ad` |
| Central status | `PUBLISHED`, observed at `2026-12-17T00:31:09Z` |
| Signed Central ZIP SHA-256 | `bd319f35988717a46d8e41a38809af5ab1438d2090381a9c8db2aaa9130543fc` |
| Core pin | `v0.1.23`, commit `d21484342a1431b018f41e753b328ad049983649`. See the Linux x86-64 archive checksum in [upstream.lock](../../upstream.lock). |

All 16 payload files and all 16 detached signatures matched the exact signed ZIP byte for byte across the [root](https://repo.maven.apache.org/maven2/jp/ydog/herdr-kt/herdr-kt/0.1.0-alpha.2/), [JVM](https://repo.maven.apache.org/maven2/jp/ydog/herdr-kt/herdr-kt-jvm/0.1.0-alpha.2/), and [Android](https://repo.maven.apache.org/maven2/jp/ydog/herdr-kt/herdr-kt-android/0.1.0-alpha.2/) publications. To repeat the comparison, run the credential-free verifier from the release checkout with the retained signed ZIP:

```sh
python3 scripts/release/central-publisher.py verify-public 0.1.0-alpha.2 central.zip \
  bd319f35988717a46d8e41a38809af5ab1438d2090381a9c8db2aaa9130543fc
```

## Verification

- All three CI jobs passed on the exact release SHA: build, pinned JVM Core, and SSH E2E.
- The [hosted candidate job](https://github.com/yDog-1/herdr-kt/actions/runs/49923464629/job/153870059276) tested the unsigned package before signing. Its payloads matched the public artifacts. The Linux x86-64 JVM local-process sample ran against pinned Core. The API 36 x86-64 Android emulator with KVM exercised the packaged AAR over strict SSH, including rejection of a wrong host key.
- A separate fresh Gradle consumer resolved both targets from Maven Central. Its JVM and Android code compiled against the #191 API. The JVM codec sample ran, and the Android consumer compiled with `compileSdk` 36. See the [compatibility results](../compatibility.md#published-preview) for what these checks do and do not establish.

## Release workflow result

The release run failed during follow-up polling after the publish request. Central returned `PUBLISHING` with a nonempty `errors` field and no package URLs (`purls`). The workflow skipped `verify-public`. Central later reported `PUBLISHED` for the same deployment. The public byte comparison and consumer checks ran outside the workflow. No reupload took place.

[#200](https://github.com/yDog-1/herdr-kt/pull/200) fixed premature failure while polling `PUBLISHING` after the release run. The fix has not completed a production release run. This release does not complete [POST-1](07-release-roadmap.md#post-1-build-the-release-cicd-pipeline-after-the-first-0x-publication) or satisfy the [1.0 acceptance criteria](../spec/release.md#final-acceptance).
