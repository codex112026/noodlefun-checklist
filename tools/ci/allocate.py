"""Owner-only offline edit of the canonical ledger. Never invoked by an Actions runner."""
import argparse
import os
import json
from pathlib import Path
import tempfile
from plan import client_sources, LEDGER, ROOT, client_digest, digest, read, require, validate_extension


def append(ledger, expected_digest, expected_last, name, source_sha, signer):
    before = ledger.read_bytes()
    require(digest(before) == expected_digest, "Ledger changed. Recheck the latest canonical copy")
    previous = json.loads(before)
    proposal = json.loads(before)
    data = proposal["android"]
    if data["highestPriorCode"] is None:
        data["highestPriorCode"] = expected_last
        data["trustedSignerSha256"] = signer
    require(signer == data["trustedSignerSha256"], "Unexpected signing identity")
    last = data["releases"][-1]["versionCode"] if data["releases"] else data["highestPriorCode"]
    require(last == expected_last, "Stale versionCode")
    data["releases"].append({"versionName": name, "versionCode": last + 1, "sourceSha256": source_sha})
    entry = validate_extension(previous, proposal)
    with tempfile.NamedTemporaryFile(dir=ledger.parent, delete=False) as handle:
        temp = Path(handle.name)
        handle.write((json.dumps(proposal, indent=2) + "\n").encode())
        handle.flush()
        os.fsync(handle.fileno())
    try:
        require(ledger.read_bytes() == before, "Ledger changed during allocation")
        os.replace(temp, ledger)
    finally:
        temp.unlink(missing_ok=True)
    return entry


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--expected-sha256", required=True)
    parser.add_argument("--confirmed-last-code", required=True, type=int)
    parser.add_argument("--signer-sha256", required=True)
    parser.add_argument("--version", required=True)
    args = parser.parse_args()
    require(not os.getenv("CI") and not os.getenv("GITHUB_ACTIONS"), "No allocation in CI")
    require(args.version == read(LEDGER)["androidVersion"], "Allocate the approved Android version")
    frozen = client_sources(ROOT)
    source_sha = client_digest(ROOT, "android", frozen)
    lock = LEDGER.with_suffix(".lock")
    lock.open("x").close()
    try:
        print(append(LEDGER, args.expected_sha256, args.confirmed_last_code,
                     args.version, source_sha, args.signer_sha256))
    finally:
        lock.unlink()


if __name__ == "__main__":
    main()
