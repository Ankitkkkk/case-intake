#!/bin/sh
set -eu
if [ "$#" -gt 1 ]; then echo "Usage: $0 [catalog-path]" >&2; exit 2; fi
catalog=${1:-}
case "$catalog" in
    '') catalog=catalog/field_catalog.json ;;
    /*) ;;
    *) catalog=$PWD/$catalog ;;
esac
cd "$(dirname "$0")"
. ./tools/offline-build.sh
"$maven" -o -q -pl intake-cli -am -DskipTests package
exec "$java_bin" -jar intake-cli/target/intake-cli-0.1.0-SNAPSHOT.jar --replay "--catalog=$catalog"
