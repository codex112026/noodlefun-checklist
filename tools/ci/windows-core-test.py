"""Run the portable Windows transfer modules against a fresh loopback Server."""
import os
from pathlib import Path
import socket
import subprocess
import tempfile
import time
import urllib.request

ROOT = Path(__file__).resolve().parents[2]


def main():
    if os.getenv("GITHUB_ACTIONS") == "true":
        raise SystemExit("Local test only")
    with tempfile.TemporaryDirectory() as tmp:
        binary = Path(tmp) / ("server.exe" if os.name == "nt" else "server")
        subprocess.run(["go", "build", "-mod=vendor", "-o", binary, "./cmd/server"],
                       cwd=ROOT / "server", check=True)
        with socket.socket() as sock:
            sock.bind(("127.0.0.1", 0))
            host = "127.0.0.1:" + str(sock.getsockname()[1])
        base = "http://" + host
        env = {k: v for k, v in os.environ.items() if not k.startswith("HOMEDROP_")}
        env.update(HOMEDROP_DATA_DIR=str(Path(tmp) / "data"), HOMEDROP_LISTEN=host,
                   HOMEDROP_REQUIRE_DEVICE_APPROVAL="false", HD_TEST_ORIGIN=base)
        server = subprocess.Popen([binary], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        try:
            opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            for _ in range(120):
                if server.poll() is not None:
                    raise RuntimeError("Local Server failed to start")
                try:
                    with opener.open(base + "/api/v1/health", timeout=1) as resp:
                        if resp.status == 200:
                            break
                except OSError:
                    time.sleep(.05)
            else:
                raise RuntimeError("Server readiness timeout")
            subprocess.run(["cargo", "test", "--locked", "--manifest-path", ROOT / "windows/tests/core/Cargo.toml",
                            "--", "--include-ignored"], env=env, check=True, cwd=ROOT)
        finally:
            server.terminate()
            server.wait()


if __name__ == "__main__":
    main()
