#!/usr/bin/env bash
# Собирает MusicHub в Docker, на компьютер ничего не ставится. Запускать в Git Bash или Linux.
#   ./build.sh        готовый exe:       dist/MusicHub.exe
#   ./build.sh test   модульные тесты:   собирает dist/tests.exe и запускает его (нужна Windows)
#   ./build.sh ui     проверки интерфейса в браузере без ядра, с «pictures» — снимки экранов в dist/pictures
#   ./build.sh copy   копия для проверок: dist/test/MusicHubTest.exe со своей папкой данных, настоящий вход не трогает
# Первый раз скачивает образ (7 ГБ) и библиотеки Windows, дальше сборка идёт из кэша.
set -euo pipefail
cd "$(dirname "$0")"
export MSYS_NO_PATHCONV=1
here=$PWD
if command -v cygpath >/dev/null; then here=$(cygpath -m "$PWD"); fi
target=x86_64-pc-windows-msvc
# Что поменять в tauri.conf.json
config='{}'

run() {
  docker run --rm --memory 7g -v "$here:/work" -w /work \
    -v musichub-cargo:/usr/local/cargo/registry -v musichub-xwin:/root/.cache -v musichub-target:/target \
    -e CARGO_TARGET_DIR=/target -e XWIN_ARCH=x86_64 -e TAURI_CONFIG="$config" \
    messense/cargo-xwin:0.25.0 bash -ceu "$1"
}

# Контейнер не может заменить запущенный exe, а отсюда он убирается: открытое приложение доработает на прежней версии
free() { rm -f "$1" 2>/dev/null || { echo "Закройте приложение: файл $1 занят"; exit 1; }; }

case "${1:-exe}" in
  exe)
    free dist/MusicHub.exe
    run "cargo xwin build --release --target $target && install -D /target/$target/release/musichub.exe dist/MusicHub.exe"
    ls -l dist/MusicHub.exe ;;
  test)
    run "cargo xwin test --no-run --target $target && install -D \$(ls -t /target/$target/debug/deps/musichub-*.exe | head -1) dist/tests.exe"
    ./dist/tests.exe "${@:2}" ;;
  copy)
    free dist/test/MusicHubTest.exe
    config='{"identifier":"local.musichub.test"}'
    run "cargo xwin build --release --features checks --target $target --target-dir /target/test && install -D /target/test/$target/release/musichub.exe dist/test/MusicHubTest.exe"
    # Рядом с updater файл — приложение, без него — установщик
    cp dist/test/MusicHubTest.exe dist/test/MusicHubUpdater.exe
    ls -l dist/test/MusicHubTest.exe ;;
  ui)
    docker run --rm --memory 2g --shm-size 512m -v "$here:/work" -w /work mcr.microsoft.com/playwright:v1.64.1-noble node test/run.mjs "${@:2}" ;;
  *) sed -n '2,7p' "$0"; exit 1 ;;
esac
