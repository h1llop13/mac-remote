#!/bin/sh
# Run in an ordinary terminal: it needs GitHub network access and browser login.
set -eu
cd "$(dirname "$0")/.."

for release_tool in git gh python3; do
  if ! command -v "$release_tool" >/dev/null 2>&1; then
    echo "Не найдена команда: $release_tool" >&2
    exit 1
  fi
done
if [ "$(git branch --show-current)" != main ]; then
  echo 'Переключись на main перед публикацией.' >&2
  exit 1
fi
if [ -n "$(git status --porcelain)" ]; then
  echo 'Сначала сохрани изменения в Git: рабочая папка должна быть чистой.' >&2
  exit 1
fi

if ! gh auth status --hostname github.com >/dev/null 2>&1; then
  gh auth login --hostname github.com --git-protocol https --web --scopes workflow
fi

# Use gh credentials for these commands only, without modifying global Git config.
git -c credential.helper= -c 'credential.helper=!gh auth git-credential' fetch origin
git merge --ff-only origin/main
release_version=$(python3 -c 'import re, xml.etree.ElementTree as E; v=E.parse("pom.xml").getroot().findtext("{http://maven.apache.org/POM/4.0.0}version"); assert re.fullmatch(r"\d+\.\d+\.\d+",v); print(v)')
if [ ! -f "releases/v$release_version.md" ]; then
  echo "Нет описания releases/v$release_version.md" >&2
  exit 1
fi

release_push_log=$(mktemp)
trap 'rm -f "$release_push_log"' EXIT HUP INT TERM
if ! git -c credential.helper= -c 'credential.helper=!gh auth git-credential' push origin main >"$release_push_log" 2>&1; then
  cat "$release_push_log" >&2
  if rg -qi 'workflow' "$release_push_log" 2>/dev/null || grep -qi 'workflow' "$release_push_log"; then
    echo 'GitHub требует разрешение на обновление workflow. Подтверди его в браузере.'
    gh auth refresh --hostname github.com --scopes workflow
    git -c credential.helper= -c 'credential.helper=!gh auth git-credential' push origin main
  else
    exit 1
  fi
else
  cat "$release_push_log"
fi

release_sha=$(git rev-parse HEAD)
release_run=''
for release_attempt in 1 2 3 4 5 6 7 8 9 10; do
  release_run=$(gh run list --repo h1llop13/mac-remote --workflow ci.yml --commit "$release_sha" --event push --limit 1 --json databaseId --jq '.[0].databaseId // empty' 2>/dev/null || true)
  if [ -n "$release_run" ]; then break; fi
  sleep 3
done
if [ -z "$release_run" ]; then
  echo 'Код отправлен, но запуск Actions пока не найден. Проверь https://github.com/h1llop13/mac-remote/actions' >&2
  exit 1
fi

echo 'Ожидаем тесты и публикацию релиза в GitHub Actions…'
gh run watch "$release_run" --repo h1llop13/mac-remote --exit-status
gh release view "v$release_version" --repo h1llop13/mac-remote --json url --jq .url
gh release view "v$release_version" --repo h1llop13/mac-remote --web
