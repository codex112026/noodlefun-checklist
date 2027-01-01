#!/usr/bin/env bash
# Run only on a trusted local machine. This is a debug test, with no release keys.
set -euo pipefail
test "${GITHUB_ACTIONS:-}" != true
root=$(cd "$(dirname "$0")/../.." && pwd)
umask 077
export R5_FIXTURE
R5_FIXTURE=$(mktemp -d)
pid=
cleanup() {
  touch "$R5_FIXTURE/stop"
  if [[ -n "$pid" ]]; then wait "$pid" || true; fi
  rm -rf -- "$R5_FIXTURE"
}
trap cleanup EXIT
cp -R "$root/server" "$R5_FIXTURE/server"
cp "$root/tools/ci/testsupport/live_test.go.in" "$R5_FIXTURE/server/cmd/server/live_test.go"
(cd "$R5_FIXTURE/server" && go test -timeout 45m -v -run '^TestAndroidLoopback$' ./cmd/server) &
pid=$!
for i in {1..300}; do
  [[ -s "$R5_FIXTURE/live.json" ]] && break
  kill -0 "$pid"
  sleep 1
done
test -s "$R5_FIXTURE/live.json"
# The temporary trust store contains only the ephemeral localhost public certificate.
keytool -importcert -alias loopback -keystore "$R5_FIXTURE/test.jks" -storepass changeit -noprompt -file "$R5_FIXTURE/cert.pem"
cat >"$R5_FIXTURE/tests.gradle" <<'GRADLE'
allprojects {
    tasks.withType(Test).configureEach {
        systemProperty 'javax.net.ssl.trustStore', System.getenv('R5_FIXTURE') + '/test.jks'
        systemProperty 'javax.net.ssl.trustStorePassword', 'changeit'
        outputs.upToDateWhen { false }
        maxHeapSize = "1500m"
        testLogging { events "passed", "failed", "skipped" }
    }
}
GRADLE
gradle --no-daemon -I "$R5_FIXTURE/tests.gradle" -p "$root/android" :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
touch "$R5_FIXTURE/stop"
wait "$pid"
pid=
