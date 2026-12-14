#!/bin/sh
set -eu
cd "$(dirname "$0")"
if [ "$#" -gt 1 ] || { [ "$#" -eq 1 ] && [ "$1" != --install ]; }; then
    echo "Usage: $0 [--install]" >&2
    exit 2
fi
install=0
if [ "${1:-}" = --install ]; then
    if [ "${INTAKE_OFFLINE:-0}" = 1 ]; then
        echo 'INTAKE_OFFLINE=1 conflicts with --install.' >&2
        exit 2
    fi
    install=1
fi
. ./tools/offline-build.sh
if ! command -v npm >/dev/null || ! node -e 'process.exit(Number(process.versions.node.split(".")[0]) < 20 ? 1 : 0)' 2>/dev/null; then
    echo 'Install Node.js 20 or later and npm before starting the review app.' >&2
    exit 1
fi

if [ "$install" = 1 ]; then
    npm ci --no-audit --no-fund --ignore-scripts
elif ! npm ls --offline --depth=0 >/dev/null 2>&1; then
    npm ci --offline --no-audit --no-fund --ignore-scripts || {
        echo 'Missing npm packages. Run ./start.sh --install once with network access.' >&2
        exit 1
    }
fi
npm run build
if [ "$install" = 1 ]; then
    ./mvnw -q -DskipTests package
else
    offline_package intake-api
fi
exec "$java_bin" -jar intake-api/target/intake-api-0.1.0-SNAPSHOT.jar
