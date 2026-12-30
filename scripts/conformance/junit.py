import xml.etree.ElementTree as ET
from collections import Counter


def text(value):
    return isinstance(value, str) and bool(value.strip()) and value == value.strip()


def junit_results(path):
    files = sorted(path.glob("*.xml"))
    if not path.is_dir() or not files:
        raise ValueError("no JUnit XML files")
    return read_suites(files)


def read_suites(files, *, require_cases=False):
    results = {}
    for file in files:
        try:
            suite = ET.parse(file).getroot()
        except LookupError as error:
            # ElementTree can raise this instead of ParseError for an unknown encoding.
            raise ValueError(f'invalid JUnit XML in {file}: {error}') from error
        if suite.tag != "testsuite":
            raise ValueError("invalid testsuite: " + str(file))
        counts = Counter(tests=0, failures=0, errors=0, skipped=0)
        for case in suite:
            if case.tag == "properties" and all(c.tag == "property" and not list(c) for c in case):
                continue
            if case.tag in ("system-out", "system-err") and not list(case):
                continue
            if case.tag != "testcase":
                raise ValueError("invalid testsuite child: " + case.tag)
            key = (case.get("classname"), case.get("name"))
            outcomes = [child.tag for child in case]
            if not all(text(k) for k in key) or key in results or "status" in case.attrib or len(outcomes) > 1 or any(x not in ("failure", "error", "skipped") for x in outcomes) or any(list(x) for x in case):
                raise ValueError("invalid or ambiguous testcase: " + repr(key))
            outcome = outcomes[0] if outcomes else "passed"
            counts["tests"] += 1
            if outcome != "passed":
                counts[{"failure": "failures", "error": "errors", "skipped": "skipped"}[outcome]] += 1
            results[key] = "failed" if outcome in ("failure", "error") else outcome
        for name in ("tests", "failures", "errors", "skipped"):
            value = suite.get(name, "")
            if not value.isascii() or not value.isdecimal() or int(value) != counts[name]:
                raise ValueError("invalid testsuite count: " + str(file) + " " + name)
        if require_cases and not counts['tests']:
            raise ValueError('empty testsuite: ' + str(file))
    return results
