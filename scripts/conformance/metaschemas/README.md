# Discovery metaschema sources

The independent RPC payload validator resolves discovery references offline. It checks the SHA-256 of each asset before use. Both assets are distributed under [Apache 2.0](LICENSE). Neither release tag has a root `NOTICE` file.

| Reference | Release asset | Tag commit | SHA-256 |
| --- | --- | --- | --- |
| `https://meta.open-rpc.org/` | [OpenRPC meta-schema 1.14.9](https://github.com/open-rpc/meta-schema/releases/download/1.14.9/open-rpc-meta-schema.json) | `ee339fd2c792f4f21ca64434c973842dc0395699` | `e5f534fb0dd9dd3598d26414e278a8c96e923ee7b54bef7009c499f4c71d0f82` |
| `https://meta.json-schema.tools` | [JSON Schema Tools meta-schema 1.8.3](https://github.com/json-schema-tools/meta-schema/releases/download/1.8.3/schema.json) | `3f340ae906f45278f62d16fc68741cd0c2d33eaf` | `88ca4358c24a2b03403e4558bd489bf0998cb62a2b6e30b6e593fb34c4a780c8` |

The release assets parsed to the same JSON as the corresponding canonical URLs. The OpenRPC document version `1.3.2` is not the meta-schema package tag `1.3.2`. The latter accepts document versions through `1.1.8`. These files are test inputs, not SDK runtime dependencies.
