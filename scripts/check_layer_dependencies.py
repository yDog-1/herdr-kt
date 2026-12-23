#!/usr/bin/env python3
"""Check commonMain layer dependencies by source directory.

Matches contiguous, unescaped SDK-qualified names in imports (including aliases
and wildcards) and in code. Skips package declarations, comments, and literals.
This is a text check, not Kotlin name resolution: it does not parse nested block
comments or string templates, or join qualified names split by whitespace.
In the generated wire file, also matches identifiers of generated RPC call
objects in the same package.
"""

import argparse
import re
import sys
from pathlib import Path

SOURCE_ROOT = Path(__file__).resolve().parents[1] / 'src/commonMain/kotlin/jp/ydog/herdr/kt'
LOW_LEVEL_LAYERS = ('protocol', 'transport')
WIRE_FILE = Path('rpc/generated/TemplatesRpc.kt')
CALLS_FILE = WIRE_FILE.with_name('RpcCalls.kt')
CALL_OBJECT = re.compile(r'^public object (\w+)\b', re.MULTILINE)
SESSION_WIRE_SYMBOLS = {
    'rpc.generated.decodeHelloResult',
    'rpc.generated.UnsupportedRpcMethods',
    'rpc.generated.Display',
    'rpc.generated.encodeDisplay',
}
# This high-level helper uses typed RPC calls but shares the session package.
FILE_TRANSFER = Path('session/FileTransfer.kt')
PACKAGE = 'jp.ydog.herdr.kt'
TOKENS = re.compile(
    r'^[ \t]*package[ \t]+\w+(?:\.\w+)*'
    r'|//[^\n]*|/\*.*?\*/'
    r'|""".*?"""|"(?:\\.|[^"\\\n])*"'
    r"|'(?:\\.|[^'\\\n])*'"
    rf'|(?<![\w.`]){re.escape(PACKAGE)}\.(?P<target>\w+(?:\.\w+)*(?:\.\*)?|\*)'
    r'|\b(?P<identifier>\w+)\b',
    re.MULTILINE | re.DOTALL,
)


def forbidden(path, target, call_objects):
    layer = path.parts[0]
    target_layer = target.partition('.')[0]
    package = '.'.join(target.split('.', 2)[:2])
    if layer in LOW_LEVEL_LAYERS:
        return target_layer != layer
    if path == WIRE_FILE:
        symbol = target.removeprefix('rpc.generated.').partition('.')[0]
        return target_layer in ('session', 'transport') or package == 'rpc.preview' or symbol in call_objects
    if package == 'rpc.generated':
        return path != FILE_TRANSFER and target not in SESSION_WIRE_SYMBOLS
    return package == 'rpc.preview'


def main():
    parser = argparse.ArgumentParser(description=__doc__.split('\n', 1)[0])
    parser.add_argument('source_root', nargs='?', type=Path, default=SOURCE_ROOT,
                        help=f'Kotlin source directory for the {PACKAGE} package (default: commonMain)')
    root = parser.parse_args().source_root
    if not root.is_dir():
        parser.error(f'not a source directory: {root}')

    paths = [path for layer in (*LOW_LEVEL_LAYERS, 'session') for path in (root / layer).rglob('*.kt')]
    if (root / WIRE_FILE).is_file():
        paths.append(root / WIRE_FILE)

    calls_path = root / CALLS_FILE
    call_objects = set(CALL_OBJECT.findall(calls_path.read_text(encoding='utf-8'))) if calls_path.is_file() else set()

    failed = False
    for path in sorted(paths):
        relative = path.relative_to(root)
        source = path.read_text(encoding='utf-8')
        for token in TOKENS.finditer(source):
            target = token['target']
            if relative == WIRE_FILE and token['identifier'] in call_objects:
                target = f'rpc.generated.{token["identifier"]}'
            if target is not None and forbidden(relative, target, call_objects):
                line = source.count('\n', 0, token.start()) + 1
                print(f'{relative.as_posix()}:{line}: forbidden dependency on {PACKAGE}.{target}',
                      file=sys.stderr)
                failed = True
    return int(failed)


if __name__ == '__main__':
    sys.exit(main())
