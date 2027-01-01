#!/usr/bin/env bash
# Run via bash. Produce one offline Docker archive on a Linux build host.
set -euo pipefail
cd "$(dirname "$0")/../.."
[[ "${BELLA_DO_IT:-}" == true ]] || { echo 'Bella Do It is required' >&2; exit 2; }
arch="${1:-amd64}"
version="${2:-}"
python3 -c 'from tools.ci.plan import authorize; authorize()'
python3 tools/ci/plan.py Server --arch "$arch" --version "$version"
version="$(python3 -c 'from tools.ci.plan import LEDGER,read; print(read(LEDGER)["server"])')"
image="lotus-homedrop-server:$version"
dest="out/server"
[[ ! -e "$dest" ]] || { echo 'Archive directory already exists. Move it before building.' >&2; exit 2; }
mkdir -p out
temp="$(mktemp -d out/.server.XXXXXXXX)"
trap 'rm -rf -- "$temp"' EXIT
docker buildx build --platform "linux/$arch" --load --build-arg "VERSION=$version" \
    -t "$image" -f server/Dockerfile server
test "$(docker image inspect --format '{{.Os}}/{{.Architecture}}' "$image")" = "linux/$arch"
file="homedrop-server-$version-linux-$arch.tar.gz"
docker save "$image" | gzip -n > "$temp/$file"
gzip -t "$temp/$file"
printf 'image=%s\nplatform=linux/%s\ncommit=%s\n' "$image" "$arch" "${GITHUB_SHA:-$(git rev-parse HEAD 2>/dev/null || echo source-archive)}" > "$temp/image-info.txt"
sed "s|@SERVER_IMAGE@|$image|g" deploy/compose.offline.yaml.in > "$temp/compose.install.yaml"
printf 'services:\n  homedrop-server:\n    image: "%s"\n    pull_policy: never\n' "$image" > "$temp/image-only.yaml"
cp deploy/check-upgrade.py "$temp/"
cp docs/r5/RECOVERY.md deploy/OFFLINE-SERVER-README.md "$temp/"
cp deploy/.env.example "$temp/environment.example"
(cd "$temp" && sha256sum "$file" image-info.txt compose.install.yaml image-only.yaml check-upgrade.py environment.example OFFLINE-SERVER-README.md RECOVERY.md > SHA256SUMS)
mv -T "$temp" "$dest"
