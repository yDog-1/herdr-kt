"""Version policy shared by release CLI entry points."""
import re

DECIMAL = r'(?:0|[1-9][0-9]*)'
MAX_VERSION_LENGTH = 80
RELEASE_VERSION = re.compile(rf'0\.{DECIMAL}\.{DECIMAL}')


def is_release_version(value):
    return len(value) <= MAX_VERSION_LENGTH and RELEASE_VERSION.fullmatch(value) is not None
