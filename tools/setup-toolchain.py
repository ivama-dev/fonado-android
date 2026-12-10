#!/usr/bin/env python3
"""Install a project-local, checksum-verified Android command-line toolchain."""
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parent.parent
DEST = ROOT / '.toolchain'
DEST.mkdir(exist_ok=True)

def fetch(url, target):
    if target.exists():
        return
    print('Downloading ' + target.name, flush=True)
    with urllib.request.urlopen(url, timeout=120) as response, target.open('wb') as output:
        shutil.copyfileobj(response, output)

def verify(path, checksum, algorithm='sha256'):
    h = hashlib.new(algorithm)
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(block)
    if h.hexdigest() != checksum.strip():
        raise ValueError('Checksum mismatch: ' + path.name)

if not (DEST / 'jdk' / 'bin' / 'java').exists():
    url = 'https://corretto.aws/downloads/latest/amazon-corretto-17-aarch64-macos-jdk.tar.gz'
    archive = DEST / 'jdk.tar.gz'
    fetch(url, archive)
    checksum = urllib.request.urlopen(url.replace('/latest/', '/latest_sha256/'), timeout=60).read().decode().split()[0]
    verify(archive, checksum)
    with tarfile.open(archive) as package:
        package.extractall(DEST / 'jdk-unpack', filter='data')
    home = next((DEST / 'jdk-unpack').glob('*/Contents/Home'))
    shutil.move(str(home), DEST / 'jdk')
    archive.unlink()
    shutil.rmtree(DEST / 'jdk-unpack')

gradle_version = '8.13'
if not (DEST / ('gradle-' + gradle_version)).exists():
    archive = DEST / 'gradle.zip'
    source = 'https://services.gradle.org/distributions/gradle-' + gradle_version + '-bin.zip'
    fetch(source, archive)
    checksum = urllib.request.urlopen(source + '.sha256', timeout=60).read().decode()
    verify(archive, checksum)
    with zipfile.ZipFile(archive) as package:
        package.extractall(DEST)
    archive.unlink()
    (DEST / ('gradle-' + gradle_version) / 'bin' / 'gradle').chmod(0o755)

sdk = DEST / 'android-sdk'
manager = sdk / 'cmdline-tools' / 'latest' / 'bin' / 'sdkmanager'
if not manager.exists():
    repository = ET.fromstring(urllib.request.urlopen('https://dl.google.com/android/repository/repository2-3.xml', timeout=60).read())
    package = next(p for p in repository.findall('remotePackage') if p.attrib.get('path') == 'cmdline-tools;latest')
    archive = next(a for a in package.findall('./archives/archive') if a.findtext('host-os') == 'macosx')
    complete = archive.find('complete')
    target = DEST / 'android-tools.zip'
    fetch('https://dl.google.com/android/repository/' + complete.findtext('url'), target)
    verify(target, complete.findtext('checksum'), complete.find('checksum').attrib.get('type', 'sha1'))
    with zipfile.ZipFile(target) as bundle:
        bundle.extractall(DEST / 'sdk-unpack')
    manager.parent.parent.mkdir(parents=True, exist_ok=True)
    shutil.copytree(DEST / 'sdk-unpack' / 'cmdline-tools', manager.parent.parent, dirs_exist_ok=True)
    for binary in manager.parent.iterdir():
        binary.chmod(0o755)
    shutil.rmtree(DEST / 'sdk-unpack')
    target.unlink()

env = dict(os.environ, JAVA_HOME=str(DEST / 'jdk'), ANDROID_HOME=str(sdk), GRADLE_USER_HOME=str(DEST / 'gradle-home'))
subprocess.run([str(manager), '--sdk_root=' + str(sdk), '--licenses'], input='y\n' * 100, text=True, env=env, check=True)
subprocess.run([str(manager), '--sdk_root=' + str(sdk), 'platforms;android-36', 'build-tools;36.0.0', 'platform-tools'], env=env, check=True)
(ROOT / 'local.properties').write_text('sdk.dir=' + str(sdk) + '\n')
print('Toolchain ready.', flush=True)
