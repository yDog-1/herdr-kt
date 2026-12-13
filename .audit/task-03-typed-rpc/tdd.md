# TDD evidence

Upstream contract: Core v0.1.23 commit `d21484342a1431b018f41e753b328ad049983649`; `schema/hc.openrpc.json` SHA-256 `bdcb6e496e43c7bd0be8d481b9b4cb6dfc0ffaf5e76b9a7ccdfd521cc56f4bc8`.

## Typed result decoder

The public-session behavior test checks the request method `templates.list`, empty named params, and returned typed record fields including optional nullable `error` and unknown fields. Its initial JVM run failed with `IllegalArgumentException: Element class kotlinx.serialization.json.JsonObject ... is not a JsonPrimitive` at generated `requiredString`, proving that the decoder read the record object instead of the named property. The generated decoder was changed to read `getValue("name"/"description"/"command")` before validating each primitive. The focused `TemplatesRpcTest` then passed.

## Unsupported schema drift

The regression test changes the pinned `TemplateInfo` root by adding `additionalProperties: false`. Before changing the generator, `python3 -m unittest scripts.test_rpc_codegen.RpcCodegenTest.test_typed_binding_generator_rejects_unsupported_model_shapes` failed at `assertNotEqual(result.returncode, 0)` with `AssertionError: 0 == 0`: unsupported schema metadata had been silently accepted. The generator now compares each complete model schema against its supported shape. The targeted Python test passes, and the final `check` run reports all 23 generator tests passing.
