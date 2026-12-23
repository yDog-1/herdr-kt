#!/usr/bin/env python3
"""Stage and publish a checked herdr-kt release via the Central Publisher API.

Run central-bundle.py check first; supply its independently recorded ZIP SHA-256.
Promotion belongs in a separately approved release environment, not a staging job.
API contract: https://central.sonatype.org/publish/publish-portal-api/
"""
import argparse
import base64
import hashlib
import http.client
import io
import json
import os
import re
import signal
import ssl
import stat
import sys
import time
import uuid
from pathlib import Path
from unicodedata import category
from urllib.parse import urlencode
from zipfile import BadZipFile, ZipFile

from release_version import MAX_VERSION_LENGTH, is_release_version

PORTAL = 'central.sonatype.com'
PUBLIC_REPOSITORY = 'repo.maven.apache.org'
API = '/api/v1/publisher'
GROUP = 'jp.ydog.herdr-kt'
BINARIES = {'herdr-kt': '.jar', 'herdr-kt-jvm': '.jar', 'herdr-kt-android': '.aar'}
MAX_BUNDLE_BYTES = 64 * 1024 * 1024
MAX_STATUS_BYTES = 128 * 1024
POLL_SECONDS = 10
POLL_TIMEOUT = 15 * 60
POLL_ATTEMPTS = 1 + POLL_TIMEOUT // POLL_SECONDS
REQUEST_TIMEOUT = 30
VALIDATION_IN_PROGRESS = ('PENDING', 'VALIDATING')


class PublisherError(Exception):
    pass


def release_version(value):
    if not is_release_version(value):
        raise argparse.ArgumentTypeError(f'expected canonical 0.MINOR.PATCH (max {MAX_VERSION_LENGTH} characters)')
    return value


def public_version(value):
    if re.fullmatch(r'0\.1\.0-alpha\.(?:[2-9]|[1-9][0-9]{1,8})', value):
        return value
    return release_version(value)


def deployment_id(value):
    if not re.fullmatch(r'[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}', value):
        raise argparse.ArgumentTypeError('expected a canonical lowercase deployment UUID')
    return value


def expected_sha256(value):
    if not re.fullmatch(r'[0-9a-fA-F]{64}', value):
        raise argparse.ArgumentTypeError('expected a SHA-256 digest (64 hex digits)')
    return value.lower()


def deployment_name(version):
    return f'herdr-kt-{version}'


def payload_names(version):
    for artifact, binary in BINARIES.items():
        stem = f'{GROUP.replace(".", "/")}/{artifact}/{version}/{artifact}-{version}'
        for suffix in (binary, '.pom', '.module', '-sources.jar', '-javadoc.jar'):
            yield stem + suffix
        if artifact == 'herdr-kt':
            yield stem + '-kotlin-tooling-metadata.json'


def checked_zip(path, digest, version):
    if path.suffix != '.zip' or not path.is_file():
        raise PublisherError('expected a regular .zip file')
    try:
        with path.open('rb') as source:
            contents = source.read(MAX_BUNDLE_BYTES + 1)
    except OSError:
        raise PublisherError('could not read the signed ZIP') from None
    if len(contents) > MAX_BUNDLE_BYTES:
        raise PublisherError('signed ZIP exceeds the 64 MiB release limit')
    if hashlib.sha256(contents).hexdigest() != digest:
        raise PublisherError('signed ZIP does not match the independently supplied SHA-256')

    expected = {name + suffix for name in payload_names(version) for suffix in ('', '.asc', '.md5', '.sha1')}
    try:
        with ZipFile(io.BytesIO(contents)) as archive:
            entries = archive.infolist()
            if (len(entries) != len(expected) or {entry.filename for entry in entries} != expected
                    or any(entry.orig_filename != entry.filename or entry.flag_bits & 1
                           or stat.S_IFMT(entry.external_attr >> 16) not in (0, stat.S_IFREG)
                           or not 0 < entry.file_size <= MAX_BUNDLE_BYTES for entry in entries)
                    or sum(entry.file_size for entry in entries) > MAX_BUNDLE_BYTES):
                raise PublisherError('ZIP does not have the expected signed release bundle layout and size')
    except BadZipFile:
        raise PublisherError('invalid signed ZIP') from None
    return contents


def valid_portal_token(token):
    try:
        encoded = token.encode('ascii')
        decoded = base64.b64decode(encoded, validate=True)
        if base64.b64encode(decoded) != encoded:
            return False
        username, password = decoded.decode('utf-8').split(':', 1)
    except ValueError:
        return False
    return bool(username and password) and not any(
        char.isspace() or category(char) == 'Cc' for char in username + password
    )


def portal_headers():
    token = os.environ.get('CENTRAL_TOKEN_BASE64', '')
    if not valid_portal_token(token):
        raise PublisherError('set CENTRAL_TOKEN_BASE64 to the exact Portal token in canonical base64')
    return {'Authorization': f'Bearer {token}'}


def request_timeout(_signal, _frame):
    raise TimeoutError


def request(host, method, path, *, headers, success, limit=MAX_STATUS_BYTES, body=None,
            deadline=None, missing_ok=False):
    timeout = REQUEST_TIMEOUT if deadline is None else min(REQUEST_TIMEOUT, deadline - time.monotonic())
    if timeout <= 0:
        raise PublisherError('polling deadline expired')
    connection = None
    # The CLI runs on Linux. A socket inactivity timeout alone does not bound a trickling response.
    handler = signal.signal(signal.SIGALRM, request_timeout)
    signal.setitimer(signal.ITIMER_REAL, timeout)
    try:
        # Unlike create_default_context(), this does not read SSLKEYLOGFILE.
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        context.load_default_certs()
        connection = http.client.HTTPSConnection(host, context=context, timeout=timeout)
        connection.request(method, path, body=body,
                           headers={**headers, 'User-Agent': 'herdr-kt-central-publisher/1'})
        with connection.getresponse() as response:
            if missing_ok and response.status == 404:
                return None
            if response.status != success:
                raise PublisherError(f'unexpected HTTP status {response.status}')
            data = response.read(limit + 1)
            if len(data) > limit or getattr(response, 'length', None):
                raise PublisherError('HTTP response too large or incomplete')
            return data
    except (OSError, http.client.HTTPException):
        raise PublisherError('HTTPS request failed or timed out') from None
    finally:
        signal.setitimer(signal.ITIMER_REAL, 0)
        signal.signal(signal.SIGALRM, handler)
        if connection is not None:
            connection.close()


def stage(version, contents, headers):
    boundary = uuid.uuid4().hex
    prefix = (f'--{boundary}\r\nContent-Disposition: form-data; name="bundle"; '
              f'filename="{deployment_name(version)}.zip"\r\n'
              'Content-Type: application/octet-stream\r\n\r\n').encode('ascii')
    body = b''.join((prefix, contents, f'\r\n--{boundary}--\r\n'.encode('ascii')))
    query = urlencode({'name': deployment_name(version), 'publishingType': 'USER_MANAGED'})
    uncertain = 'deployment may already exist; inspect Portal, do not retry'
    try:
        result = request(PORTAL, 'POST', f'{API}/upload?{query}', body=body, success=201, limit=128,
                         headers={**headers, 'Content-Type': f'multipart/form-data; boundary={boundary}'})
    except PublisherError as error:
        raise PublisherError(f'upload outcome unconfirmed: {error}; {uncertain}') from None
    try:
        identifier = deployment_id(result.decode('ascii').strip())
    except (UnicodeError, argparse.ArgumentTypeError):
        raise PublisherError(f'upload outcome unconfirmed: invalid deployment UUID; {uncertain}') from None
    print(identifier, flush=True)


def unique_fields(pairs):
    fields = dict(pairs)
    if len(fields) != len(pairs):
        raise ValueError('duplicate JSON field')
    return fields


def reject_non_json_number(_value):
    raise ValueError('non-JSON number')


def read_status(version, identifier, headers, deadline=None, *, wait_target=None):
    raw = request(PORTAL, 'POST', f'{API}/status?id={identifier}', headers=headers, success=200,
                  deadline=deadline)
    try:
        data = json.loads(raw, object_pairs_hook=unique_fields, parse_constant=reject_non_json_number)
    except (ValueError, RecursionError):
        raise PublisherError('invalid Portal status JSON') from None
    if (not isinstance(data, dict) or data.get('deploymentId') != identifier
            or data.get('deploymentName') != deployment_name(version)):
        raise PublisherError('Portal status does not match the expected deployment ID and name')
    state = data.get('deploymentState')
    if state not in (*VALIDATION_IN_PROGRESS, 'VALIDATED', 'PUBLISHING', 'PUBLISHED', 'FAILED'):
        raise PublisherError('unrecognized Portal deployment state')
    # After promotion, Portal can report diagnostics and omit coordinates while still publishing.
    publishing_in_progress = wait_target == 'PUBLISHED' and state == 'PUBLISHING'
    validation_in_progress = wait_target == 'VALIDATED' and state in VALIDATION_IN_PROGRESS
    errors = data.get('errors', {})
    diagnostic = None
    if not isinstance(errors, dict):
        diagnostic = 'errors payload is not an object'
    elif errors and not publishing_in_progress:
        diagnostic = 'Portal reported deployment errors'
    if state == 'FAILED' or (diagnostic and not validation_in_progress):
        raise PublisherError(f'{state}: {diagnostic or "deployment failed"}; inspect Portal for details')
    expected = sorted(f'pkg:maven/{GROUP}/{artifact}@{version}' for artifact in BINARIES)
    android_aar = f'pkg:maven/{GROUP}/herdr-kt-android@{version}?type=aar'
    purls = data.get('purls', [])
    empty_allowed = purls == [] and (state in VALIDATION_IN_PROGRESS or publishing_in_progress)
    if not empty_allowed and (not isinstance(purls, list) or not all(isinstance(p, str) for p in purls)
                              or sorted(purls) not in (expected, sorted([*expected, android_aar]))):
        raise PublisherError(f'{state}: Portal coordinates do not match the three expected release components')
    if diagnostic:
        print(f'central-publisher: {state}: {diagnostic}; continuing validation polling', file=sys.stderr)
    return state


def poll(check, label):
    deadline = time.monotonic() + POLL_TIMEOUT
    for attempt in range(POLL_ATTEMPTS):
        if time.monotonic() >= deadline:
            break
        if check(deadline):
            return
        remaining = deadline - time.monotonic()
        if attempt + 1 == POLL_ATTEMPTS or remaining <= 0:
            break
        time.sleep(min(POLL_SECONDS, remaining))
    raise PublisherError(f'timed out waiting for {label}')


def wait_status(version, identifier, headers, target):
    earlier = VALIDATION_IN_PROGRESS if target == 'VALIDATED' else ('VALIDATED', 'PUBLISHING')

    def check(deadline):
        state = read_status(version, identifier, headers, deadline, wait_target=target)
        if state == target:
            return True
        if state not in earlier:
            raise PublisherError(f'{state}: Portal deployment is not on the expected path to {target}')
        return False

    poll(check, target)


def promote(version, identifier, headers):
    state = read_status(version, identifier, headers)
    if state != 'VALIDATED':
        raise PublisherError(f'{state}: promotion requires the deployment to be VALIDATED')
    try:
        request(PORTAL, 'POST', f'{API}/deployment/{identifier}', headers=headers, success=204, limit=0)
    except PublisherError:
        raise PublisherError('publish outcome unconfirmed; inspect this deployment in Portal, do not retry') from None


def verify_public(contents, version):
    # Central may generate checksums; compare all release payloads and detached signatures directly.
    pending = sorted(name + suffix for name in payload_names(version) for suffix in ('', '.asc'))
    with ZipFile(io.BytesIO(contents)) as archive:
        def check(deadline):
            still_missing = []
            for name in pending:
                size = archive.getinfo(name).file_size
                actual = request(PUBLIC_REPOSITORY, 'GET', '/maven2/' + name, headers={}, success=200,
                                 limit=size, deadline=deadline, missing_ok=True)
                if actual is None:
                    still_missing.append(name)
                elif actual != archive.read(name):
                    raise PublisherError(f'public bytes differ from the signed ZIP: {name}')
            pending[:] = still_missing
            return not pending

        poll(check, 'public Maven Central release files')


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='command', required=True)
    for name in ('stage', 'wait-validated', 'promote', 'wait-published', 'verify-public'):
        command = commands.add_parser(name)
        command.add_argument('version', type=public_version if name == 'verify-public' else release_version)
        if name in ('stage', 'verify-public'):
            command.add_argument('zip', type=Path)
            command.add_argument('expected_sha256', type=expected_sha256)
        else:
            command.add_argument('deployment_id', type=deployment_id)
    args = parser.parse_args(argv)
    try:
        if args.command in ('stage', 'verify-public'):
            contents = checked_zip(args.zip, args.expected_sha256, args.version)
            if args.command == 'stage':
                stage(args.version, contents, portal_headers())
            else:
                verify_public(contents, args.version)
        else:
            headers = portal_headers()
            if args.command == 'promote':
                promote(args.version, args.deployment_id, headers)
            else:
                target = 'VALIDATED' if args.command == 'wait-validated' else 'PUBLISHED'
                wait_status(args.version, args.deployment_id, headers, target)
    except (PublisherError, BadZipFile) as error:
        print(f'central-publisher: {error}', file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
