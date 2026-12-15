#!/usr/bin/env python3
"""Build a self-contained macOS .app with jpackage; never launch or install it."""
import hashlib
import os
from pathlib import Path
import plistlib
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

if sys.platform != 'darwin':
    raise SystemExit('Build the macOS application on a Mac.')
root = Path(__file__).resolve().parents[1]
version = ET.parse(root / 'pom.xml').getroot().findtext('{http://maven.apache.org/POM/4.0.0}version')
if not re.fullmatch(r'\d+\.\d+\.\d+', version or ''):
    raise SystemExit('Expected a release version such as 0.4.0')
# jpackage requires a positive first component for CFBundleVersion.
# Keep the public 0.x version in CFBundleShortVersionString below.
major, minor, patch = version.split('.')
bundle_version = f'{int(major)+1}.{minor}.{patch}'
java_home = os.environ.get('JAVA_HOME')
if not java_home:
    java_home = subprocess.check_output(['/usr/libexec/java_home', '-v', '21'], text=True).strip()
java_home = Path(java_home)
jpackage = java_home / 'bin/jpackage'
if not jpackage.is_file():
    raise SystemExit('JDK with jpackage is required.')
settings = subprocess.run([str(java_home / 'bin/java'), '-XshowSettings:properties', '-version'], capture_output=True, text=True, check=True)
match = re.search(r'os.arch\s*=\s*(\S+)', settings.stderr)
arch = {'aarch64': 'arm64', 'arm64': 'arm64', 'x86_64': 'x64', 'amd64': 'x64'}.get(match.group(1) if match else '')
if not arch:
    raise SystemExit('Unsupported JDK architecture')
jar = root / 'target' / f'mac-remote-{version}.jar'
if not jar.is_file():
    raise SystemExit('Build the JAR with mvn package first.')
dist = root / 'dist'
dist.mkdir(exist_ok=True)

with tempfile.TemporaryDirectory(prefix='macos-build-', dir=root / 'target') as temporary:
    temporary = Path(temporary)
    source = temporary / 'input'
    source.mkdir()
    shutil.copyfile(jar, source / jar.name)
    subprocess.run([
        str(jpackage), '--type', 'app-image', '--name', 'MacRemote',
        '--input', str(source), '--dest', str(temporary / 'image'),
        '--main-jar', jar.name, '--main-class', 'dev.h1llop.macremote.Main',
        '--app-version', bundle_version, '--vendor', 'h1llop13',
        '--description', 'Mac Remote — пульт для Mac с iPhone',
        '--mac-package-identifier', 'dev.h1llop.macremote',
        '--java-options', '-Dmacremote.desktop=true',
        '--java-options', '-Dmacremote.capture=$APPDIR/../Helpers/ScreenStream',
        '--java-options', '-Dapple.awt.UIElement=true',
        '--add-modules', 'java.desktop,jdk.httpserver,jdk.management,java.net.http,java.sql,jdk.crypto.ec',
    ], check=True)
    app = temporary / 'image/MacRemote.app'
    helper = app / 'Contents/Helpers/ScreenStream'
    helper.parent.mkdir(exist_ok=True)
    target_arch = 'arm64' if arch == 'arm64' else 'x86_64'
    compiler = ['xcrun', 'swiftc', '-O', '-parse-as-library', '-target', f'{target_arch}-apple-macos13.0',
                '-module-cache-path', str(root / 'target/swift-cache'), str(root / 'native/ScreenStream.swift')]
    subprocess.run([*compiler, '-o', str(helper)], check=True)
    # Exercise the actual JPEG encoder on generated pixel buffers, without screen access.
    test = temporary / 'FrameTest'
    subprocess.run([*compiler, '-D', 'TEST_FEED', str(root / 'native/FrameTest.swift'), '-o', str(test)], check=True)
    for args in (['--fast'], []):
        frames = subprocess.check_output([str(test), *args], timeout=15)
        previous = None
        for _ in range(2):
            size = int.from_bytes(frames[:4], 'big')
            data, frames = frames[4:4+size], frames[4+size:]
            if not (4 <= size <= 4*1024*1024 and len(data) == size and data[:2] == bytes.fromhex('ffd8')
                    and data[-2:] == bytes.fromhex('ffd9') and data != previous):
                raise SystemExit('ScreenStream produced missing, invalid or repeated frames.')
            previous = data
    subprocess.run(['/usr/bin/codesign', '--force', '--sign', '-', '--identifier',
                    'dev.h1llop.macremote.ScreenStream', str(helper)], check=True)
    plist = app / 'Contents/Info.plist'
    with plist.open('rb') as file:
        info = plistlib.load(file)
    info.update(LSUIElement=True, CFBundleDisplayName='Mac Remote', CFBundleShortVersionString=version, NSHighResolutionCapable=True,
                NSAppleEventsUsageDescription='Mac Remote использует System Events для блокировки экрана по запросу владельца.')
    with plist.open('wb') as file:
        plistlib.dump(info, file)
    subprocess.run(['/usr/bin/codesign', '--force', '--deep', '--sign', '-', str(app)], check=True)
    subprocess.run(['/usr/bin/codesign', '--verify', '--deep', '--strict', str(app)], check=True)
    destination = dist / f'macos-{arch}' / version / 'MacRemote.app'
    destination.parent.mkdir(parents=True, exist_ok=True)
    if destination.exists():
        with (destination / 'Contents/Info.plist').open('rb') as file:
            previous = plistlib.load(file)
        if previous.get('CFBundleIdentifier') != 'dev.h1llop.macremote':
            raise SystemExit('Refusing to overwrite an unrelated app bundle')
        shutil.rmtree(destination)
    shutil.copytree(app, destination, symlinks=True)
    archive = dist / f'mac-remote-{version}-macos-{arch}-app.zip'
    subprocess.run(['/usr/bin/ditto', '-c', '-k', '--sequesterRsrc', '--keepParent', str(destination), str(archive)], check=True)
    checksum = dist / f'SHA256SUMS-macos-{arch}'
    checksum.write_text(f'{hashlib.sha256(archive.read_bytes()).hexdigest()}  {archive.name}\n')
    print(destination)
    print(archive)
