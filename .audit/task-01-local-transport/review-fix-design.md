# Review fix sketch

## Close lifecycle

Finding: `close()` marks `closed` and returns early on later calls. A termination timeout can therefore skip stream closure permanently, and a later close cannot retry process termination.

Shapes considered:

1. Track separate `closing`, `closed`, and process-exited states. This duplicates state already observable through `Process.isAlive` and adds transitions to every close path.
2. Keep `closed` as the I/O admission flag, but make every `close()` call retry process termination and close all owned streams in a `finally` path. Treat `Process.isAlive` as the process-state authority.

Choose shape 2. It prevents new I/O after the first close while repeated calls can retry a failed termination attempt. Stream closure runs regardless of whether the process exits before the deadline. Use bounded waits, keep the existing exception when forced termination does not complete, and permit a later `close()` to try again.

## KDoc

Remove claims broader than the implementation. Describe configuration without repeating constructor validation. Describe process errors as operation or lifecycle errors. State that configured environment entries replace inherited entries without claiming control over OS-added variables or process credentials.
