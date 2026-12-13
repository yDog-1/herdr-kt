#!/usr/bin/env python3
"""Print the JVM test tally from the last jvmTest run, so event-02-check.log's claim is verifiable."""

import glob
import re

TOTAL = 0
SKIPPED = 0
FAILURES = 0
ERRORS = 0
for result in sorted(glob.glob("build/test-results/jvmTest/TEST-*.xml")):
    text = open(result).read()
    match = re.search(
        r'<testsuite name="([^"]+)" tests="(\d+)" skipped="(\d+)" failures="(\d+)" errors="(\d+)"',
        text,
    )
    name, tests, skipped, failures, errors = match.group(1), *map(int, match.groups()[1:])
    TOTAL += tests
    SKIPPED += skipped
    FAILURES += failures
    ERRORS += errors
    if "Event" in name or "Channel" in name or skipped or failures or errors:
        print(f"{name}\ttests={tests}\tskipped={skipped}\tfailures={failures}\terrors={errors}")
print(f"\ntotal\tjvm tests={TOTAL}\tskipped={SKIPPED}\tfailures={FAILURES}\terrors={ERRORS}")
