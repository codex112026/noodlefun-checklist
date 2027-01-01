#!/usr/bin/env bash
# No remote writes; test only in a local disposable Server copy.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT
cp -R "$root/server/." "$temp/"
cp "$root/tools/ci/testsupport/initialization_identity_test.go.in" "$temp/cmd/server/initialization_identity_test.go"
(cd "$temp" && go test -v -run '^TestInitializationIdentityContract$' ./cmd/server)
