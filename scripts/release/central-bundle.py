#!/usr/bin/env python3
"""Preflight a retained herdr-kt candidate or assemble or check its signed Central ZIP offline."""
import argparse
import hashlib
import json
import re
import stat
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
from pathlib import Path
from zipfile import BadZipFile, ZIP_DEFLATED, ZipFile

GROUP = 'jp.ydog.herdr-kt'
PACKAGING = {'herdr-kt': 'jar', 'herdr-kt-jvm': 'jar', 'herdr-kt-android': 'aar'}
CHECKSUMS = ('.md5', '.sha1')
SIDECARS = ('.asc', *CHECKSUMS)
MAX_ZIP_BYTES = 1_000_000_000
MAX_SIGNATURE_BYTES = 65_536
MAVEN_POM = '{http://maven.apache.org/POM/4.0.0}'


def release_version(value):
    number = r'(?:0|[1-9][0-9]*)'
    prerelease = rf'(?:{number}|[0-9]*[A-Za-z-][0-9A-Za-z-]*)'
    build = r'[0-9A-Za-z-]+'
    semver = rf'{number}\.{number}\.{number}(?:-{prerelease}(?:\.{prerelease})*)?(?:\+{build}(?:\.{build})*)?'
    if not re.fullmatch(semver, value) or 'snapshot' in value.lower():
        raise argparse.ArgumentTypeError('a concrete non-SNAPSHOT SemVer is required')
    return value


def artifact_stem(artifact, version):
    return f'{artifact}/{version}/{artifact}-{version}'


def module_reference(artifact, version):
    return {'group': GROUP, 'module': artifact, 'version': version,
            'url': f'../../{artifact_stem(artifact, version)}.module'}


def check_pom(name, data, artifact, binary, version):
    pom = ET.fromstring(data)
    expected = {'groupId': GROUP, 'artifactId': artifact, 'version': version}
    if (pom.tag != MAVEN_POM + 'project'
            or any([item.text for item in pom.findall(MAVEN_POM + key)] != [value]
                   for key, value in expected.items())
            or pom.findtext(MAVEN_POM + 'packaging', 'jar') != binary):
        raise ValueError(f'incorrect coordinates or packaging: {name}')


def check_module(name, data, artifact, version, filenames):
    metadata = json.loads(data)
    component = metadata['component']
    owner = module_reference('herdr-kt', version)
    if artifact == 'herdr-kt':
        owner['url'] = None
    if any(component.get(key) != value for key, value in owner.items()):
        raise ValueError(f'incorrect coordinates: {name}')

    targets = ({target: module_reference(target, version) for target in PACKAGING if target != artifact}
               if artifact == 'herdr-kt' else {})
    linked = set()
    for variant in metadata['variants']:
        if 'available-at' in variant:
            ref = variant['available-at']
            target = ref['module']
            if target not in targets or any(ref.get(key) != value for key, value in targets[target].items()):
                raise ValueError(f'incorrect variant reference: {name}: {ref}')
            linked.add(target)
        for file in variant.get('files', []):
            if file['url'] not in filenames:
                raise ValueError(f'incorrect variant file reference: {name}: {file["url"]}')
    if missing := targets.keys() - linked:
        raise ValueError(f'missing variant references: {name}: {sorted(missing)}')


def read_candidate(bundle, version):
    manifest = json.loads((bundle / 'manifest.json').read_text())
    expected = [version, 'true']
    if [manifest['version'], manifest['android']] != expected:
        raise ValueError(f'expected retained {version} candidate with Android enabled')
    verifier = Path(__file__).with_name('bundle-manifest.py')
    metadata = subprocess.check_output([sys.executable, verifier, 'verify', bundle],
                                       text=True, timeout=120).splitlines()
    if metadata != expected:
        raise ValueError(f'expected retained {version} candidate with Android enabled')

    payload = {}
    for artifact, binary in PACKAGING.items():
        stem = f'{GROUP.replace(".", "/")}/{artifact_stem(artifact, version)}'
        suffixes = [f'.{binary}', '.pom', '.module', '-sources.jar', '-javadoc.jar']
        if artifact == 'herdr-kt':
            suffixes.append('-kotlin-tooling-metadata.json')
        for suffix in suffixes:
            name = stem + suffix
            candidate_entry = 'repository/' + name
            digest = manifest['files'].get(candidate_entry)
            if digest is None:
                raise ValueError(f'missing Central component: {name}')
            data = (bundle / candidate_entry).read_bytes()
            if hashlib.sha256(data).hexdigest() != digest:
                raise ValueError(f'candidate changed during preparation: {name}')
            payload[name] = data
        pom, module = stem + '.pom', stem + '.module'
        check_pom(pom, payload[pom], artifact, binary, version)
        check_module(module, payload[module], artifact, version,
                     {f'{artifact}-{version}{suffix}' for suffix in suffixes})
    return payload


def checksum(suffix, data):
    return hashlib.new(suffix[1:], data, usedforsecurity=False).hexdigest().encode('ascii')


def gpg(home, *args):
    return subprocess.run(
        ['gpg', '--no-options', '--homedir', home, '--no-tty', '--disable-dirmngr',
         '--no-auto-key-locate', '--no-auto-key-retrieve', '--no-auto-key-import', *args],
        stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, text=True, errors='replace', timeout=120,
    )


def check_signature(home, fingerprint, name, data, signature, scratch):
    if not (signature.startswith(b'-----BEGIN PGP SIGNATURE-----\n')
            and signature.rstrip().endswith(b'-----END PGP SIGNATURE-----')):
        raise ValueError(f'expected an armored detached signature: {name}')
    payload_file = scratch / 'payload'
    signature_file = scratch / 'signature.asc'
    payload_file.write_bytes(data)
    signature_file.write_bytes(signature)
    result = gpg(home, '--batch', '--status-fd', '1', '--verify', signature_file, payload_file)
    statuses = [line.split()[1:] for line in result.stdout.splitlines() if line.startswith('[GNUPG:] ')]
    valid = [fields for fields in statuses if fields[:1] == ['VALIDSIG']]
    good = sum(fields[:1] == ['GOODSIG'] for fields in statuses)
    if result.returncode or good != 1 or len(valid) != 1 or len(valid[0]) < 11:
        raise ValueError(f'invalid signature: {name}')
    fields = valid[0]
    if fields[9] != '00':
        raise ValueError(f'expected a binary-document signature: {name}')
    if (fields[1], fields[10]) != (fingerprint, fingerprint):
        raise ValueError(f'signature does not match the requested primary fingerprint: {name}')


def check_zip(path, payload, home, fingerprint, scratch):
    if path.stat().st_size > MAX_ZIP_BYTES:
        raise ValueError('ZIP exceeds the 1 GB Portal limit')
    expected = {name + suffix for name in payload for suffix in ('', *SIDECARS)}
    with ZipFile(path) as archive:
        entries = archive.infolist()
        if any(info.orig_filename != info.filename for info in entries):
            raise ValueError('normalized ZIP entry name is not allowed')
        names = [info.filename for info in entries]
        missing = expected.difference(names)
        extra = set(names).difference(expected)
        if missing or extra:
            raise ValueError(f'ZIP entries: missing {sorted(missing)}, unexpected {sorted(extra)}')
        if len(names) != len(expected):
            raise ValueError('ZIP contains duplicate entries')
        if any(stat.S_IFMT(info.external_attr >> 16) not in (0, stat.S_IFREG)
               for info in entries):
            raise ValueError('ZIP contains a non-regular entry')
        for name, data in payload.items():
            if archive.getinfo(name).file_size != len(data) or archive.read(name) != data:
                raise ValueError(f'ZIP payload differs from retained candidate: {name}')
            for suffix in CHECKSUMS:
                sidecar = name + suffix
                digest = checksum(suffix, data)
                if archive.getinfo(sidecar).file_size != len(digest) or archive.read(sidecar) != digest:
                    raise ValueError(f'incorrect checksum: {sidecar}')
            sidecar = name + '.asc'
            if archive.getinfo(sidecar).file_size > MAX_SIGNATURE_BYTES:
                raise ValueError(f'signature is too large: {sidecar}')
            check_signature(home, fingerprint, name, data, archive.read(sidecar), scratch)


def assemble(path, payload, home, fingerprint, scratch):
    staged = scratch / 'central.zip'
    payload_file = scratch / 'payload'
    signature_file = scratch / 'signature.asc'
    with ZipFile(staged, 'x', compression=ZIP_DEFLATED) as archive:
        for name, data in payload.items():
            payload_file.write_bytes(data)
            result = gpg(home, '--local-user', fingerprint + '!', '--armor', '--output',
                         signature_file, '--detach-sign', payload_file)
            if result.returncode:
                raise ValueError(f'signing failed: {name}')
            archive.writestr(name, data)
            archive.writestr(name + '.asc', signature_file.read_bytes())
            signature_file.unlink()
            for suffix in CHECKSUMS:
                archive.writestr(name + suffix, checksum(suffix, data))
    check_zip(staged, payload, home, fingerprint, scratch)
    path.hardlink_to(staged)


def signed_bundle(args, parser):
    if not re.fullmatch(r'[0-9A-Fa-f]{40}', args.fingerprint):
        parser.error('--fingerprint must be a full 40-hex-digit OpenPGP fingerprint')
    if not args.gnupg_home.is_dir():
        parser.error('--gnupg-home must be an existing directory')
    fingerprint = args.fingerprint.upper()
    home = args.gnupg_home.resolve()
    path = args.zip.parent.resolve() / args.zip.name
    if path.suffix != '.zip' or any(path.is_relative_to(directory) for directory in
                                    (args.candidate.resolve(), home)):
        parser.error('use a .zip path outside the retained bundle and GnuPG home')
    if args.mode == 'assemble' and (path.exists() or path.is_symlink()):
        raise FileExistsError(f'output already exists: {path}')
    payload = read_candidate(args.candidate, args.version)
    if args.mode == 'assemble':
        with tempfile.TemporaryDirectory(prefix='.central-', dir=path.parent) as scratch:
            assemble(path, payload, home, fingerprint, Path(scratch))
    else:
        with tempfile.TemporaryDirectory(prefix='central-check-') as scratch:
            check_zip(path, payload, home, fingerprint, Path(scratch))
    print(f'Checked {len(payload)} signed components in {path}')


def main():
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    modes = parser.add_subparsers(dest='mode', required=True)
    for mode, help_text in (
        ('preflight', 'validate the unsigned candidate without a ZIP or GnuPG'),
        ('assemble', 'sign the candidate and assemble a new ZIP'),
        ('check', 'verify a signed ZIP against the retained candidate with the public key'),
    ):
        sub = modes.add_parser(mode, help=help_text, allow_abbrev=False)
        sub.add_argument('candidate', type=Path, help='trusted retained publication bundle directory')
        sub.add_argument('--version', required=True, type=release_version,
                         help='independently selected exact non-SNAPSHOT SemVer')
        if mode != 'preflight':
            sub.add_argument('zip', type=Path, help='Portal ZIP outside the retained bundle and GnuPG home')
            sub.add_argument('--gnupg-home', required=True, type=Path, help='existing local GnuPG home')
            sub.add_argument('--fingerprint', required=True, help='full fingerprint of the primary signing key')
    args = parser.parse_args()
    try:
        if args.mode == 'preflight':
            payload = read_candidate(args.candidate, args.version)
            print(f'Checked {len(payload)} unsigned components for {args.version} in {args.candidate}')
        else:
            signed_bundle(args, parser)
    except (OSError, ValueError, KeyError, TypeError, AttributeError, ET.ParseError, BadZipFile,
            RuntimeError, subprocess.SubprocessError) as error:
        parser.exit(1, f'Central bundle: {error}\n')


if __name__ == '__main__':
    main()
