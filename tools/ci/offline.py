"""Emit edition A to stdout. Never edits the current checkout or triggers a workflow."""
from pathlib import Path
import re
import sys


def offline(source):
    text, count = re.subn(r"^ +# BEGIN MANUAL ONLY\n.*?^ +# END MANUAL ONLY\n",
                          "", source, flags=re.MULTILINE | re.DOTALL)
    if count != 3 or any(s in text for s in ("publish:", "packages: write", "contents: write",
                                             "GH_TOKEN", "ghcr.io", "lotusVienna/")):
        raise ValueError("Unexpected manual workflow. Review edition A before use")
    # Only the manual edition receives the original Android signing credentials.
    start = text.index("      - name: Sign release and verify the pinned certificate")
    upload = text.index("      - uses: actions/upload-artifact@", start)
    text = text[:start] + '''      - name: Build separate Android preview without release credentials
        shell: bash
        env:
          APP_VERSION: ${{ needs.plan.outputs.android }}
        run: python tools/ci/android_debug.py --parallel --version="$APP_VERSION"
''' + text[upload:]
    text = text.replace("name: homedrop-android\n", "name: homedrop-android-preview\n", 1)
    text = text.replace("path: out/android/", "path: out/android-preview/", 1)
    if "ANDROID_KEY" in text or "client.py Android" in text or "out/android-preview/" not in text:
        raise ValueError("Unsafe preview workflow")
    start = text.index("      - name: Install digest-pinned Minisign verifier")
    upload = text.index("      - uses: actions/upload-artifact@", start)
    text = text[:start] + """      - name: Build Windows test installer without signing credentials
        shell: pwsh
        env:
          APP_VERSION: ${{ needs.plan.outputs.windows }}
        run: python tools/ci/client.py Windows --preview --version="$env:APP_VERSION"
""" + text[upload:]
    text = text.replace("name: homedrop-windows\n", "name: homedrop-windows-test\n", 1).replace("path: out/windows/", "path: out/windows-test/", 1)
    # Reviewed R5 ledger pin; update only after authorized version allocation.
    old_pin = "  ANDROID_LEDGER_SHA256: ${{ vars.ANDROID_LEDGER_SHA256 }}"
    if text.count(old_pin) != 1:
        raise ValueError("Unexpected ledger configuration")
    text = text.replace(old_pin, "  ANDROID_LEDGER_SHA256: 'dcc7634ac2c1a0ef3363ca91f561660a7799f9c1f606c810843afa4f197a929a'")
    if "secrets." in text or "vars." in text:
        raise ValueError("Offline workflow must not reference secrets")
    return text.replace("HomeDrop Manual Build", "HomeDrop Offline Build", 1).rstrip() + "\n"


if __name__ == "__main__":
    path = Path(__file__).resolve().parents[2] / ".github/workflows/homedrop-manual.yml"
    sys.stdout.buffer.write(offline(path.read_text(encoding="utf-8")).encode())
