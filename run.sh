#!/bin/sh
set -eu
cd "$(dirname "$0")"
if ! command -v mvn >/dev/null 2>&1; then
  echo 'Нужны JDK 21+ и Maven. На Mac с Homebrew: brew install openjdk@21 maven' >&2
  exit 1
fi
mvn --batch-mode -q verify
if command -v xcrun >/dev/null 2>&1 && xcrun --find swiftc >/dev/null 2>&1; then
  arch=$(uname -m)
  if xcrun swiftc -O -parse-as-library -target "${arch}-apple-macos13.0" native/ScreenStream.swift -o target/ScreenStream; then
    exec java "-Dmacremote.capture=$PWD/target/ScreenStream" -jar target/mac-remote-0.8.0.jar
  fi
fi
echo 'Прямой эфир недоступен без компилятора Swift. Для него можно использовать MacRemote.app.'
exec java -jar target/mac-remote-0.8.0.jar
