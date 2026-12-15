#!/bin/sh
set -eu
cd "$(dirname "$0")"
if ! command -v mvn >/dev/null 2>&1; then
  echo 'Нужны JDK 21+ и Maven. На Mac с Homebrew: brew install openjdk@21 maven' >&2
  exit 1
fi
mvn --batch-mode -q verify
exec java -jar target/mac-remote-0.7.0.jar
