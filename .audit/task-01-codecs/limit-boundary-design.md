# JSONL maximum limit boundary

Root cause: `encode` appends LF with `bytes.size + 1`, but `JsonLineLimits` accepted `Int.MAX_VALUE`; a line of that configured size would wrap the array length negative. The parser's internal byte lengths and Kotlin byte arrays are `Int`-indexed.

Two shapes considered:

1. Change `maxLineBytes` to `Long` and add conversions/checks at every allocation and index boundary. This expands the public API but cannot make byte arrays larger than `Int` addressable and leaves more conversion paths to audit.
2. Keep the public `Int` size type and reject values greater than `Int.MAX_VALUE - 1`, preserving room for the mandatory LF in `bytes.size + 1`.

Initially chose shape 2 with `Int.MAX_VALUE - 1`, which prevented overflow in the final output array length. Independent runtime review then found that JVM UTF-8 encoding can overflow an intermediate allocation estimate before the output array is created. On JDK 17, 715,827,883 copies of U+0100 passed a 1,431,655,766-byte configured bound, then `String.getBytes` overflowed its `3 * message.length` temporary capacity and threw `NegativeArraySizeException`.

The corrected shape 2 caps `maxLineBytes` at `Int.MAX_VALUE / 3`. Malformed UTF-16 is rejected, and UTF-8 byte length is never less than UTF-16 code-unit count, so any accepted message has `message.length <= maxLineBytes`; three times that count stays representable. This also leaves room for the appended LF. The existing 1 MiB default remains unchanged. The regression rejects `Int.MAX_VALUE / 3 + 1` and accepts the exact maximum. It failed before the cap change with `AssertionError` and passed after it. The ceiling guarantees representable integer sizing only. It does not guarantee that the runtime can allocate the intermediate or output arrays at that size; the public docs state this limitation.
