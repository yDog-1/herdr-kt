# Follow-up review regressions, red

The second independent review found two remaining issues.

- Before the boolean fix, `nix develop --command ./gradlew jvmTest --tests dev.herdr.sdk.session.ServerStatusRpcTest --no-daemon -PrpcPython=python3` failed `statusRejectsNonCanonicalBooleanTokens`: `TRUE` and `False` were accepted by `booleanOrNull`.
- Before restoring the public template type, `nix develop --command ./gradlew jvmTest --tests dev.herdr.sdk.session.TemplatesRpcTest --no-daemon -PrpcPython=python3` failed Kotlin compilation because the prior `OptionalNullableString` symbol was missing.

The follow-up review identified the public getter's source and JVM signature as compatibility-sensitive. The implementation now retains `OptionalNullableString` for `TemplateInfo.error` and uses generic `OptionalNullable<T>` for the new status fields.

The final review found a compatibility change in `templates.list`'s malformed-response exception. Before the fix, `nix develop --command ./gradlew jvmTest --tests dev.herdr.sdk.session.TemplatesRpcTest.templatesListPreservesMissingRequiredFieldException --no-daemon -PrpcPython=python3` failed because the decoder threw `IllegalArgumentException` instead of the previous `NoSuchElementException`. The templates decoder now keeps `getValue` for its original required fields; new `server.status` decoding retains explicit required-field errors.
