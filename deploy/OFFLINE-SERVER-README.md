# HomeDrop 0.6.0-alpha.12 离线安装与升级

在独立目录解包并执行 `sha256sum -c SHA256SUMS`，核对镜像架构后用 docker load 导入指定 tar.gz。不要把离线包解压到运行目录。

- 首装才使用 compose.install.yaml。仅在空目录将它复制为 compose.yaml，按需创建权限 600 的 .env，配置强口令、数据卷权限和专用可信 HTTPS 入口。默认 bridge 映射必须检查 IPv4/IPv6 暴露。
- 升级前保留旧镜像，私密备份原项目全部配置、.env、密钥与公钥。停止写入并备份一致的数据目录。核对当前实际容器与原配置一致，尤其核实 network_mode、ports、监听、代理及卷路径。勿导出敏感配置到日志。
- 在原项目目录按原顺序带上全部 Compose 文件、原项目名与环境变量。以单文件为例，运行 `python3 /独立目录/check-upgrade.py compose.yaml`。此检查只读，失败则停止。无 Python 时在本机私密核对合并前后的 docker compose config，仅允许 image 和 pull_policy 不同。host 不配置 ports。当前回环监听 127.0.0.1:8789 和仅信任 127.0.0.1/32 适用于已验证的同机 host 隧道。bridge 须核实实际入口地址与隔离，不得直接信任网关或整段网络。
- 核对无误后运行 `docker compose -f compose.yaml -f /独立目录/image-only.yaml up -d --no-deps --pull never --no-build homedrop-server`。日后管理继续带上该覆盖文件，或仅将已核对的镜像标签与 never 策略写入原配置。勿使用首装模板覆盖现有配置。
- 复核 HTTPS 管理、设备身份、历史、待收与取件。回退时停写，保留失败现场，按原配置和旧镜像恢复，核对数据格式与新增记录后决定是否恢复备份，避免丢失新任务或撤销记录。禁止 down -v。
