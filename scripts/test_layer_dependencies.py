#!/usr/bin/env python3
"""Exercise the layer guard on Kotlin files on disk."""

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

CHECKER = Path(__file__).with_name('check_layer_dependencies.py').resolve()
PACKAGE = 'jp.ydog.herdr.kt'


class LayerDependencyTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)

    def write_kotlin(self, path, source):
        target = self.root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_text(source, encoding='utf-8')

    def check(self):
        return subprocess.run([sys.executable, str(CHECKER), str(self.root)],
                              text=True, capture_output=True)

    def assert_violations(self, *expected):
        result = self.check()
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertEqual(sorted(result.stderr.splitlines()), sorted(expected))

    def test_session_rejects_other_generated_symbols_wildcards_and_preview(self):
        self.write_kotlin('session/HerdrSession.kt', f'''package {PACKAGE}.session

import {PACKAGE}.rpc.generated.HelloRpc as Handshake
import {PACKAGE}.rpc.generated.*
import {PACKAGE}.rpc.generated.Display.*
import {PACKAGE}.rpc.preview.*
import {PACKAGE}.rpc.preview.Display

val writer = {PACKAGE}.rpc.generated.FileWriteRpc
''')
        self.assert_violations(
            f'session/HerdrSession.kt:3: forbidden dependency on {PACKAGE}.rpc.generated.HelloRpc',
            f'session/HerdrSession.kt:4: forbidden dependency on {PACKAGE}.rpc.generated.*',
            f'session/HerdrSession.kt:5: forbidden dependency on {PACKAGE}.rpc.generated.Display.*',
            f'session/HerdrSession.kt:6: forbidden dependency on {PACKAGE}.rpc.preview.*',
            f'session/HerdrSession.kt:7: forbidden dependency on {PACKAGE}.rpc.preview.Display',
            f'session/HerdrSession.kt:9: forbidden dependency on {PACKAGE}.rpc.generated.FileWriteRpc',
        )

    def test_protocol_and_transport_accept_only_their_own_internal_layer(self):
        self.write_kotlin('protocol/nested/Codec.kt', f'''package {PACKAGE}.protocol.nested
import {PACKAGE}.protocol.Frame
import {PACKAGE}.transport.ByteStreamTransport
import {PACKAGE}.*
''')
        self.write_kotlin('transport/Stream.kt', f'''package {PACKAGE}.transport
import {PACKAGE}.transport.internal.IO
import {PACKAGE}.protocol.Frame
import {PACKAGE}.events.Event
import {PACKAGE}.rpc.contract.Display
''')
        self.assert_violations(
            f'protocol/nested/Codec.kt:3: forbidden dependency on {PACKAGE}.transport.ByteStreamTransport',
            f'protocol/nested/Codec.kt:4: forbidden dependency on {PACKAGE}.*',
            f'transport/Stream.kt:3: forbidden dependency on {PACKAGE}.protocol.Frame',
            f'transport/Stream.kt:4: forbidden dependency on {PACKAGE}.events.Event',
            f'transport/Stream.kt:5: forbidden dependency on {PACKAGE}.rpc.contract.Display',
        )

    def test_file_transfer_exception_is_exact_and_generated_only(self):
        self.write_kotlin('session/FileTransfer.kt', f'''package {PACKAGE}.session
import {PACKAGE}.rpc.generated.FileWriteRpc
import {PACKAGE}.rpc.preview.FutureRpc
''')
        self.write_kotlin('session/nested/FileTransfer.kt',
                          f'import {PACKAGE}.rpc.generated.FileWriteRpc\n')
        self.assert_violations(
            f'session/FileTransfer.kt:3: forbidden dependency on {PACKAGE}.rpc.preview.FutureRpc',
            f'session/nested/FileTransfer.kt:1: forbidden dependency on {PACKAGE}.rpc.generated.FileWriteRpc',
        )

    def test_session_accepts_wire_contracts_and_ignores_non_references(self):
        self.write_kotlin('session/ChannelStream.kt', f'''package {PACKAGE}.session
import {PACKAGE}.protocol.Frame
import {PACKAGE}.transport.ByteStreamTransport
import {PACKAGE}.rpc.contract.Display as ContractDisplay
import {PACKAGE}.rpc.generated.decodeHelloResult as decodeHello
import {PACKAGE}.rpc.generated.UnsupportedRpcMethods
import {PACKAGE}.rpc.generated.Display
import {PACKAGE}.rpc.generated.encodeDisplay
import {PACKAGE}.rpc.generated_extra.Other
import example.{PACKAGE}.rpc.generated.HelloRpc
// import {PACKAGE}.rpc.generated.HelloRpc
/*
import {PACKAGE}.rpc.preview.*
*/
val sample = "{PACKAGE}.rpc.generated.HelloRpc"
val sampleRaw = """{PACKAGE}.rpc.preview.HelloRpc"""
''')
        result = self.check()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stderr, '')

    def test_generated_wire_file_cannot_depend_on_session_transport_or_preview(self):
        self.write_kotlin('rpc/generated/TemplatesRpc.kt', f'''package {PACKAGE}.rpc.generated
import {PACKAGE}.session.HerdrSession as Session
import {PACKAGE}.transport.*
import {PACKAGE}.protocol.Frame

val preview = {PACKAGE}.rpc.preview.FutureRpc
''')
        self.assert_violations(
            f'rpc/generated/TemplatesRpc.kt:2: forbidden dependency on {PACKAGE}.session.HerdrSession',
            f'rpc/generated/TemplatesRpc.kt:3: forbidden dependency on {PACKAGE}.transport.*',
            f'rpc/generated/TemplatesRpc.kt:6: forbidden dependency on {PACKAGE}.rpc.preview.FutureRpc',
        )

    def test_wire_rejects_same_package_call_objects(self):
        self.write_kotlin('rpc/generated/RpcCalls.kt', f'''package {PACKAGE}.rpc.generated
public object HelloRpc
''')
        self.write_kotlin('rpc/generated/TemplatesRpc.kt', f'''package {PACKAGE}.rpc.generated
// HelloRpc is not used by the wire decoder.
val help = "See HelloRpc.decode"
val first = HelloRpc.decode(value)
val second = {PACKAGE}.rpc.generated.HelloRpc.decode(value)
''')
        self.assert_violations(
            f'rpc/generated/TemplatesRpc.kt:4: forbidden dependency on {PACKAGE}.rpc.generated.HelloRpc',
            f'rpc/generated/TemplatesRpc.kt:5: forbidden dependency on {PACKAGE}.rpc.generated.HelloRpc.decode',
        )

    def test_generated_rpc_calls_provider_can_depend_on_session_and_transport(self):
        self.write_kotlin('rpc/generated/TemplatesRpc.kt', f'''package {PACKAGE}.rpc.generated
import {PACKAGE}.protocol.Frame
import kotlinx.serialization.json.JsonObject
''')
        self.write_kotlin('rpc/generated/RpcCalls.kt', f'''package {PACKAGE}.rpc.generated
import {PACKAGE}.session.HerdrSession
import {PACKAGE}.transport.ByteStreamTransport
''')
        result = self.check()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stderr, '')


class RepositoryLayerDependencyTest(unittest.TestCase):
    def test_repository_common_main_passes(self):
        result = subprocess.run([sys.executable, str(CHECKER)], text=True, capture_output=True)
        self.assertEqual((result.returncode, result.stdout, result.stderr), (0, '', ''))


if __name__ == '__main__':
    unittest.main()
