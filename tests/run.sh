#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
classes="$(mktemp -d)"
trap 'rm -rf -- "$classes"' EXIT
javac -d "$classes" app/src/main/java/id/iingstd/remote/Wire.java tests/WireTest.java
java -cp "$classes" id.iingstd.remote.WireTest
