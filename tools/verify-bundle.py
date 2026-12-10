#!/usr/bin/env python3
"""Verify the signed Fonado Play bundle without reading private signing material.

Uses the project JDK and cached bundletool dependencies, without downloading tools.
AAB ZIP offsets are not APK offsets: check ELF load segments and the bundle's 16 KB
packaging instruction here; verify generated/installable APK ZIP alignment separately.
"""
from pathlib import Path
import argparse
import hashlib
import json
import os
import re
import ssl
import struct
import subprocess
import sys
import tempfile
from xml.etree import ElementTree
from zipfile import ZipFile


PROJECT = Path(__file__).resolve().parent.parent
ANDROID = '{http://schemas.android.com/apk/res/android}'
CERTIFICATE = re.compile(r'-----BEGIN CERTIFICATE-----\s+.*?-----END CERTIFICATE-----', re.S)
SIGNATURE = re.compile(r'META-INF/[^/]+\.(SF|RSA|DSA|EC)', re.I)


def run(arguments, *, timeout=180):
    result = subprocess.run([str(value) for value in arguments], capture_output=True,
                            text=True, timeout=timeout, env=os.environ | {'LC_ALL': 'C'})
    if result.returncode:
        raise ValueError(Path(str(arguments[0])).name + ' verification failed')
    return result.stdout


def certificate_der(text):
    certificates = CERTIFICATE.findall(text)
    if len(certificates) != 1:
        raise ValueError('Exactly one upload signing certificate is required')
    return ssl.PEM_cert_to_DER_cert(certificates[0])


def bundletool_command(jdk):
    cache = PROJECT / '.toolchain/gradle-home/caches/modules-2/files-2.1'
    tools = sorted((cache / 'com.android.tools.build/bundletool').glob('*/*/bundletool-*.jar'))
    if not tools:
        raise ValueError('Cached bundletool is unavailable; build with the project toolchain first')
    jars = [tools[-1], *sorted(path for path in cache.rglob('*.jar') if path not in tools)]
    return [jdk / 'bin/java', '-Duser.language=en', '-Duser.country=US', '-cp',
            os.pathsep.join(str(path) for path in jars),
            'com.android.tools.build.bundletool.BundleToolMain']


def check_archive(bundle):
    checked = 0
    abis = set()
    with ZipFile(bundle) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise ValueError('Duplicate ZIP entries are forbidden')
        signatures = [name for name in names if SIGNATURE.fullmatch(name)]
        files = [name for name in signatures if name.upper().endswith('.SF')]
        blocks = [name for name in signatures if not name.upper().endswith('.SF')]
        if (len(files) != 1 or len(blocks) != 1
                or files[0].rsplit('.', 1)[0] != blocks[0].rsplit('.', 1)[0]):
            raise ValueError('Bundle must have exactly one JAR signature')
        for entry in archive.infolist():
            parts = entry.filename.split('/')
            if (len(parts) != 4 or parts[1] != 'lib'
                    or parts[2] not in ('arm64-v8a', 'x86_64') or not parts[3].endswith('.so')):
                continue
            data = archive.read(entry)
            if len(data) < 64 or data[:6] != b'\x7fELF\x02\x01':
                raise ValueError('Unexpected 64-bit ELF format')
            offset, = struct.unpack_from('<Q', data, 32)
            size, count = struct.unpack_from('<HH', data, 54)
            if size < 56 or not count or offset + size * count > len(data):
                raise ValueError('Invalid ELF program headers')
            segments = 0
            for index in range(count):
                header = struct.unpack_from('<IIQQQQQQ', data, offset + size * index)
                if header[0] != 1:
                    continue
                segments += 1
                if header[7] < 16384 or (header[2] - header[3]) % 16384:
                    raise ValueError('Native library requires a 16 KB rebuild')
            if not segments:
                raise ValueError('ELF library has no loadable segments')
            abis.add(parts[2])
            checked += 1
    if not checked or 'arm64-v8a' not in abis:
        raise ValueError('No Android arm64 native SIP libraries found')
    return checked, sorted(abis)


def verify_signature(bundle, public_certificate, jdk):
    expected = certificate_der(public_certificate.read_text(encoding='ascii'))
    actual = certificate_der(run([jdk / 'bin/keytool', '-J-Duser.language=en',
        '-printcert', '-rfc', '-jarfile', bundle]))
    if actual != expected:
        raise ValueError('Bundle signer does not match the expected public upload certificate')
    # Trust this one public certificate explicitly. A Play upload key is self-signed;
    # this avoids ignoring strict-verification errors for unrelated certificate issues.
    # This temporary store contains no private key and never opens the real keystore.
    with tempfile.TemporaryDirectory(prefix='fonado-public-signer-') as temporary:
        folder = Path(temporary)
        password = folder / 'public-store-password'
        password.write_text('temporary-public-certificates-only', encoding='ascii')
        password.chmod(0o600)
        store = folder / 'public-certificates.p12'
        run([jdk / 'bin/keytool', '-J-Duser.language=en', '-importcert', '-noprompt',
             '-alias', 'expected-upload-certificate', '-storetype', 'PKCS12',
             '-keystore', store, '-storepass:file', password, '-file', public_certificate])
        output = run([jdk / 'bin/jarsigner', '-J-Duser.language=en', '-J-Duser.country=US',
            '-verify', '-strict', '-verbose', '-certs', '-keystore', store,
            '-storetype', 'PKCS12', '-storepass:file', password, bundle])
        if 'jar verified.' not in output or re.search(r'jar is unsigned|unsigned entries', output, re.I):
            raise ValueError('Bundle has an invalid signature or unsigned entries')
    return ':'.join(f'{value:02X}' for value in hashlib.sha256(actual).digest())


def verify_bundle(bundle, public_certificate, jdk, expected_version, expected_name):
    libraries, abis = check_archive(bundle)
    fingerprint = verify_signature(bundle, public_certificate, jdk)
    command = bundletool_command(jdk)
    run([*command, 'validate', '--bundle=' + str(bundle)])
    manifest = ElementTree.fromstring(run([*command, 'dump', 'manifest', '--bundle=' + str(bundle)]))
    sdk = manifest.find('uses-sdk')
    package = manifest.get('package')
    target = sdk.get(ANDROID + 'targetSdkVersion') if sdk is not None else None
    version = manifest.get(ANDROID + 'versionCode')
    version_name = manifest.get(ANDROID + 'versionName')
    if (package, target, version, version_name) != ('ai.fonado.android', '36', str(expected_version), expected_name):
        raise ValueError('Unexpected package, target SDK or version in actual bundle')
    config = json.loads(run([*command, 'dump', 'config', '--bundle=' + str(bundle)]))
    native = config.get('optimizations', {}).get('uncompressNativeLibraries', {})
    if native.get('enabled') is not True or native.get('alignment') != 'PAGE_ALIGNMENT_16K':
        raise ValueError('Bundle must request 16 KB alignment for generated native APK libraries')
    return {'status': 'verified', 'bundle': str(bundle), 'package': package,
        'version_code': int(version), 'version_name': manifest.get(ANDROID + 'versionName'),
        'target_sdk': int(target), 'signature': 'strict JAR verification; one expected signer; no unsigned entries',
        'certificate_sha256': fingerprint, 'native_64_bit_libraries': libraries,
        'native_64_bit_abis': abis, 'native_elf_alignment': '16 KB',
        'bundle_native_apk_alignment': 'PAGE_ALIGNMENT_16K',
        'bundle_sha256': hashlib.sha256(bundle.read_bytes()).hexdigest(),
        'device_or_push_test': 'not performed'}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('bundle', nargs='?', type=Path,
        default=PROJECT / 'app/build/outputs/bundle/release/app-release.aab')
    parser.add_argument('--certificate', type=Path, default=Path.home() /
        'Documents/.fonado-android-secrets/release-signing/fonado-upload-certificate.pem')
    parser.add_argument('--jdk', type=Path, default=PROJECT / '.toolchain/jdk')
    parser.add_argument('--version-code', type=int, default=3)
    parser.add_argument('--version-name', default='0.2.0')
    args = parser.parse_args()
    print(json.dumps(verify_bundle(args.bundle.resolve(), args.certificate.resolve(),
                                  args.jdk.resolve(), args.version_code, args.version_name), indent=2))


if __name__ == '__main__':
    try:
        main()
    except Exception as error:
        print(json.dumps({'status': 'failed', 'error_type': type(error).__name__,
                          'error': str(error) if isinstance(error, ValueError) else 'Bundle verification did not complete'}),
              file=sys.stderr)
        sys.exit(1)
