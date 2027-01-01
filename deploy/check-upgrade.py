"""Read-only check. Resolve the original project and add only an offline image override."""
import ipaddress
import json
from pathlib import Path
import subprocess
import sys


def check(old, new):
    service = "homedrop-server"
    base = old["services"][service]
    updated = new["services"][service]
    if not updated.get("image", "").startswith("lotus-homedrop-server:") or updated.get("pull_policy") != "never":
        raise ValueError("离线镜像或拉取策略异常")
    for key in ("image", "pull_policy"):
        base.pop(key, None)
        updated.pop(key, None)
    if old != new:
        raise ValueError("除镜像及拉取策略以外还有配置变化")
    env = base.get("environment", {})
    host = base.get("network_mode") == "host"
    listen = env.get("HOMEDROP_LISTEN") or ":8788"
    addr, _, port = listen.rpartition(":")
    if host and base.get("ports"):
        raise ValueError("host 与端口映射冲突")
    if not host and addr.strip("[]") in ("localhost","127.0.0.1","::1"):
        raise ValueError("非 host 的回环监听无法通过容器端口映射访问")
    if not host and base.get("ports") and not any(str(p["target"]) == port for p in base["ports"]):
        raise ValueError("映射目标端口与监听不一致")
    proxies = [ipaddress.ip_network(v.strip(), strict=False) for v in (env.get("HOMEDROP_TRUSTED_PROXIES") or "").split(",") if v.strip()]
    if env.get("HOMEDROP_CLIENT_IP_HEADER") and not proxies:
        raise ValueError("已设置客户端 IP 头但缺少可信代理")
    if not host and proxies and all(p.is_loopback for p in proxies):
        raise ValueError("非 host 却仅信任回环地址，请核实真实代理来源，禁止默认信任 Docker 网段")
    if host and addr in ("", "0.0.0.0", "[::]"):
        print("警告：host 监听所有接口，请核对 WAN IPv4 和 IPv6 暴露风险")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit("请在原项目目录依次传入原有全部 Compose 文件")
    cmd = ["docker", "compose"]
    for filename in sys.argv[1:]:
        if not Path(filename).is_file():
            sys.exit("缺少原有 Compose 文件")
        cmd.extend(["-f", filename])
    def config(args):
        result = subprocess.run(args + ["config", "--format", "json"], capture_output=True, check=True)
        return json.loads(result.stdout)
    try:
        check(config(cmd), config(cmd + ["-f", str(Path(__file__).resolve().with_name("image-only.yaml"))]))
    except (OSError, KeyError, TypeError, ValueError, subprocess.CalledProcessError) as err:
        if type(err) is ValueError and str(err).startswith(("离线","除","host","非","映射","已设置")):
            sys.exit(str(err))
        sys.exit("无法验证原项目或代理配置，请停止升级并在本机核对")
    print("解析配置一致。仍须与运行中实例、实际代理来源及挂载路径核对。")
