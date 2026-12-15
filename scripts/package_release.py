#!/usr/bin/env python3
"""Package the built JAR, a launcher and public config; never include local state."""
import hashlib
from pathlib import Path
import re
import shutil
import xml.etree.ElementTree as ET
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

root = Path(__file__).resolve().parents[1]
version = ET.parse(root / 'pom.xml').getroot().findtext('{http://maven.apache.org/POM/4.0.0}version')
if not re.fullmatch(r'\d+\.\d+\.\d+', version or ''):
    raise SystemExit('Expected a release version such as 0.3.0')

dist = root / 'dist'
dist.mkdir(exist_ok=True)
name = f'mac-remote-{version}'
jar = dist / f'{name}.jar'
shutil.copyfile(root / 'target' / jar.name, jar)
archive = dist / f'{name}-macos.zip'
launcher = f'#!/bin/sh\nset -eu\ncd "$(dirname "$0")"\nexec java -jar "{jar.name}"\n'
readme = f'''# Mac Remote {version}

Нужны macOS и JDK 21 или новее. Maven для этого архива не нужен.\nДля прямого эфира скачай MacRemote.app. В JAR нет модуля захвата.

1. Распакуй архив.
2. Открой терминал в распакованной папке и выполни:

   sh start.command

3. На Mac откроется страница с QR-кодом. Подключи iPhone к тому же Wi-Fi,
   наведи камеру на QR и открой ссылку. Также можно ввести 6 цифр вручную.

Остановка: Control + C в терминале. Терминал оставь открытым.

Для своих настроек один раз скопируй config.example.properties в
config.properties, отредактируй его и перезапусти сервер.

Прямой запуск: java -jar {jar.name}

Скриншотам и блокировке могут понадобиться разрешения macOS.
Версия предназначена для доверенной домашней сети и использует HTTP.

Документация: https://github.com/h1llop13/mac-remote
'''
with ZipFile(archive, 'w', compression=ZIP_DEFLATED) as output:
    for source, target in [
        (jar, jar.name),
        (root / 'config.example.properties', 'config.example.properties'),
        (root / 'LICENSE', 'LICENSE'),
        (root / 'src/main/resources/META-INF/LICENSE-ZXING.txt', 'LICENSE-ZXING.txt'),
        (root / 'src/main/resources/META-INF/NOTICE', 'NOTICE'),
    ]:
        output.write(source, f'{name}/{target}')
    output.writestr(f'{name}/README.md', readme)
    entry = ZipInfo(f'{name}/start.command')
    entry.create_system = 3
    entry.external_attr = 0o100755 << 16
    entry.compress_type = ZIP_DEFLATED
    output.writestr(entry, launcher)

checksums = dist / 'SHA256SUMS'
artifacts = sorted(file for file in dist.glob(f'{name}*') if file.is_file() and file.suffix in {'.jar','.zip'})
checksums.write_text(''.join(f'{hashlib.sha256(file.read_bytes()).hexdigest()}  {file.name}\n' for file in artifacts))
for file in [jar, archive, checksums]:
    print(file.relative_to(root))
