#!/usr/bin/env python3
"""Create once or verify/reuse protected local Play upload signing material."""
from pathlib import Path
import argparse
import fcntl
import hashlib
import json
import os
import secrets
import ssl
import stat
import subprocess
import sys
import tempfile

PROJECT = Path(__file__).resolve().parent.parent
ALIAS = 'fonado-upload'

def protected(path):
    info = path.lstat()
    if (not stat.S_ISREG(info.st_mode) or info.st_mode & 0o077
            or info.st_uid != os.getuid()):
        raise ValueError('Signing files must be regular, owner-only files')

def new_file(path, content):
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
    with os.fdopen(descriptor, 'wb') as stream:
        stream.write(content)
        stream.flush()
        os.fsync(stream.fileno())

def keytool(binary, arguments):
    result = subprocess.run([str(binary), '-J-Duser.language=en', *arguments],
                            capture_output=True, timeout=120)
    if result.returncode:
        raise RuntimeError('Keytool signing operation failed; existing material was not replaced')
    return result.stdout

def exported_certificate(binary, store, alias, password_file):
    result = keytool(binary, ['-exportcert', '-rfc', '-keystore', str(store),
                             '-storetype', 'PKCS12', '-storepass:file', str(password_file), '-alias', alias])
    text = result.decode('ascii')
    start, end = text.find('-----BEGIN CERTIFICATE-----'), text.find('-----END CERTIFICATE-----')
    if start < 0 or end < start:
        raise ValueError('Upload certificate unavailable')
    return text[start:end + len('-----END CERTIFICATE-----')] + '\n'

def create_or_verify(folder, binary):
    store, properties, certificate = (folder / name for name in
        ('fonado-upload.p12', 'signing.properties', 'fonado-upload-certificate.pem'))
    exists = [path.exists() or path.is_symlink() for path in (store, properties, certificate)]
    if any(exists) and not all(exists):
        raise ValueError('Partial signing setup exists; refusing to overwrite or rotate it')
    created = not any(exists)
    with tempfile.TemporaryDirectory(prefix='.keytool-', dir=folder) as temporary:
        temporary = Path(temporary)
        password_file = temporary / 'password'
        if created:
            password = secrets.token_urlsafe(36)
            new_file(password_file, password.encode())
            generated = temporary / 'upload.p12'
            keytool(binary, ['-genkeypair', '-noprompt', '-alias', ALIAS, '-keyalg', 'RSA',
                '-keysize', '4096', '-sigalg', 'SHA256withRSA', '-validity', '10000',
                '-dname', 'CN=Fonado Android Upload', '-storetype', 'PKCS12', '-keystore', str(generated),
                '-storepass:file', str(password_file), '-keypass:file', str(password_file)])
            generated.chmod(0o600)
            public = exported_certificate(binary, generated, ALIAS, password_file)
            config = ('storeFile=' + str(store) + '\nstorePassword=' + password
                      + '\nkeyAlias=' + ALIAS + '\nkeyPassword=' + password + '\n')
            os.link(generated, store)  # Fail rather than replace an existing key.
            new_file(properties, config.encode())
            new_file(certificate, public.encode('ascii'))
        else:
            for path in (store, properties, certificate): protected(path)
            values = dict(line.split('=', 1) for line in properties.read_text().splitlines() if line)
            if (set(values) != {'storeFile', 'storePassword', 'keyAlias', 'keyPassword'}
                    or values['storeFile'] != str(store) or values['keyAlias'] != ALIAS
                    or values['storePassword'] != values['keyPassword']):
                raise ValueError('Existing signing configuration does not match this upload key')
            new_file(password_file, values['storePassword'].encode())
            public = exported_certificate(binary, store, ALIAS, password_file)
            if ssl.PEM_cert_to_DER_cert(public) != ssl.PEM_cert_to_DER_cert(certificate.read_text()):
                raise ValueError('Stored upload certificate does not match the protected key')
    for path in (store, properties, certificate): protected(path)
    fingerprint = hashlib.sha256(ssl.PEM_cert_to_DER_cert(public)).hexdigest().upper()
    print(json.dumps({'created': created, 'existing_key_reused': not created,
        'signing_directory': str(folder), 'certificate_sha256': ':'.join(fingerprint[i:i+2] for i in range(0,64,2)),
        'private_material_printed': False}))

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--directory', type=Path,
        default=Path.home() / 'Documents/.fonado-android-secrets/release-signing')
    parser.add_argument('--keytool', type=Path, default=PROJECT / '.toolchain/jdk/bin/keytool')
    args = parser.parse_args()
    folder = args.directory.absolute()
    if folder.is_symlink():
        raise ValueError('Signing directory must not be a symlink')
    folder = folder.resolve()
    if folder.is_relative_to(PROJECT) or any(c in str(folder) for c in '\r\n\\'):
        raise ValueError('Signing material must stay outside the project')
    folder.mkdir(mode=0o700, parents=True, exist_ok=True)
    info = folder.lstat()
    if not stat.S_ISDIR(info.st_mode) or info.st_mode & 0o077 or info.st_uid != os.getuid():
        raise ValueError('Signing directory must be owner-only and not a symlink')
    descriptor = os.open(folder / '.upload-key.lock', os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW, 0o600)
    try:
        fcntl.flock(descriptor, fcntl.LOCK_EX | fcntl.LOCK_NB)
        create_or_verify(folder, args.keytool)
    finally:
        os.close(descriptor)

if __name__ == '__main__':
    try: main()
    except Exception as error:
        print(json.dumps({'status': 'failed', 'error_type': type(error).__name__}), file=sys.stderr)
        sys.exit(1)
