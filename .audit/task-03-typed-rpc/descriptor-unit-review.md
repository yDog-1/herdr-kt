# Descriptor unit review triage

Two independent read-only reviewers ran at `7f4c46f` plus the uncommitted unit
diff. Both reported no high or medium defect in the new bindings. Accepted fixes
are in the working tree; declined items stay open as the next unit's design input.

## Accepted and fixed

- Generated file emitted two `ExperimentalSerializationApi` opt-in warnings from
  `JsonPrimitive(ULong)` at the former lines 262-263. The header now carries
  `@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)`, a
  generator test asserts it, and `./gradlew --rerun-tasks check` compiles without
  warnings. Encoding behavior is unchanged: the review proved the mangled JVM
  overload writes an unquoted number up to `ULong.MAX_VALUE`.
- Collision guards covered schema names only. A schema property named
  `additionalProperties`, or a parameter named `session` or `params`, produced
  Kotlin that cannot compile instead of a located `CodegenError`. Both now fail
  generation with the member location, proven by two new generator tests
  (`reserved model property`, and `session`/`params` subtests).
- `FileRpcTest.readRejectsMissingRequiredResultField` asserted only the exception
  type. It now asserts the message names `text`.

## Declined, with reason

- Keep `LEGACY_OPTIONAL_NULLABLE_STRINGS` and `LEGACY_METHOD_NAMES`. The kickoff
  requires protecting the existing `templates.list` API, and both entries are
  schema-validated so they cannot drift. Removing them is its own unit.
- Keep the schema-text assertions in `scripts/test_rpc_codegen.py`. For a code
  generator the generated source is the artifact under test.

## Open, for the next unit

- `Member(required, nullable)` cannot express optional non-null members or schema
  defaults, which covers 55 schema sites and blocks most of the remaining 31
  methods. The suggested `Presence` enum (`Required`, `RequiredNullable`,
  `OptionalNullable`, `OptionalDefaulted`) is the structural fix.
- Integer handling is three tables keyed differently, which blocks `uint16`,
  `uint8`, `int32`, and non-zero minima. One `format -> ScalarSpec(kotlin,
  decoder, min, max)` table carries both.
- The 154-line `RUNTIME_HELPERS` Kotlin string is library code in a Python
  literal. Moving it to a real Kotlin source file ends the doubled backslashes,
  the `@file:Suppress("TooManyFunctions")`, and the lack of compile checking.
- Line wrapping uses three unrelated heuristics, one of which re-derives a decode
  expression it already had. Emitting unwrapped and formatting once would remove
  them.
- Schema `description` values are accepted and then discarded, so the generated
  API lost the base file's single hand-written KDoc on `TemplateInfo`. The pinned
  components carry no `description`, so no schema-derived KDoc can replace it.
- One generated file mixes runtime helpers, models, and bindings and is named
  after one method. Splitting it is a follow-up.
