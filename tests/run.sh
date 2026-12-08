#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
classes="$(mktemp -d)"
trap 'rm -rf -- "$classes"' EXIT
javac -d "$classes" app/src/main/java/id/iingstd/remote/Wire.java tests/WireTest.java
java -cp "$classes" id.iingstd.remote.WireTest
if [[ -n "${ANDROID_HOME:-}" && -f "$ANDROID_HOME/platforms/android-35/android.jar" ]]; then
    android="$ANDROID_HOME/platforms/android-35/android.jar"
    javac -cp "$android:$classes" -d "$classes" app/src/main/java/id/iingstd/remote/Tls.java tests/TlsLoopbackTest.java
    (
        cd "$classes"
        keytool -genkeypair -alias fixture -keyalg RSA -keysize 2048 -dname CN=local-fixture \
            -storetype PKCS12 -keystore fixture.p12 -storepass test-only -validity 2 -noprompt
        java -cp "$classes:$android" id.iingstd.remote.TlsLoopbackTest
    )
fi
