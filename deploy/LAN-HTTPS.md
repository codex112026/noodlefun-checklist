> 2026-12-31 最终确认：设备 Token 和设备文件均不通过明文 HTTP。`http://192.168.100.1:8789` 只可用于无身份的健康检查、普通浏览器取件（取件内容在 HTTP 上不加密；敏感内容使用 HTTPS）。管理后台仅 HTTPS。应用凭证管理、在线恢复、所有受保护 API 仅 HTTPS。禁止将 origin 端口转发至公网，Docker/NAT 下需依赖主机 ACL；切勿扩大可信代理范围。

# HomeDrop：内网 HTTPS 入口与真实连接状态

## 已知部署与限制
- 用户本轮指定内网 HTTP origin：`http://192.168.100.1:8789`；公网保持原配置（例如 `https://drop.lotus-vienna.com`）。
- 8789 是本项目 Compose 模板的主机 HTTP 端口；历史 iStoreOS 实机曾映射 8788（不是本轮实测）。不要擅自修改现有映射；先检查 8789 确实连接到同一实例。
- Cloudflare Tunnel 公网证书并不会自动让内网 IP:8789 变为 HTTPS。HTTP 私网地址虽合法，HTTPS 身份的设备凭证及文件不能发送给明文 HTTP origin。两端允许保存此地址作为记录，但不会尝试以其传输，也不会自动改成 https://IP:8789。
- 保持证书、主机名及设备认证校验；不新增跳过校验、明文自动回退、Cloudflare Origin CA 特殊信任或自签名白名单。Windows 原生 ureq 使用内置 webpki 公共根信任；仅在系统安装私有根证书并不保证其可用。Android 正式应用默认信任系统 CA。推荐公开信任 CA 签发的域名证书。

## 推荐部署（示例，不属于默认 Compose，不自动安装）
1. 在路由器或可信的同机反代新增独立 HTTPS 入口，例如 `https://drop-lan.lotus-vienna.com:9443`。域名和端口只是建议，需实际分配、调整 DNS 及检查端口冲突。不要将此端口暴露到公网。
2. 用局域网 DNS 把该域名解析为 `192.168.100.1`。避免把此名称经 Cloudflare 橙云代理；使用本地 DNS 或 split DNS。用 DNS-01 等方法为该名称签发并定期续期**两端已经信任**的证书，完整链与主机名必须匹配；不要把私钥放进项目 ZIP。
3. 同机 HTTPS 反代至实际 HomeDrop HTTP origin（优先 loopback `127.0.0.1:8789`，避免凭证经过明文网络）；以下 `lan-nginx.conf.example` 仅作配置示例。配置证书路径、实际监听地址、实际 LAN ACL、上传限制、代理超时和防火墙。保留现有公网 Tunnel。若使用不同主机，反代到 origin 的链路也应使用可信加密或独立受保护通道。
4. 将 Server 的 `HOMEDROP_LAN_URL` 设置为已部署的**完整 HTTPS 内网入口**。只信任经过实测的直接反代来源 CIDR，反代必须覆盖请求者提供的代理头；不要扩大现有 Cloudflare 信任范围。只在备份及检查后由管理员重新应用 Compose，勿清空数据目录。
5. Android / Windows 保留原公网地址和原身份。内网地址可以填写该 HTTPS URL；如果仍保留原 HTTP 地址或留空，可自动学习 Server 经主地址发布的 HTTPS LAN URL。手动填写的可用 HTTPS 优先于 Server 发布值；如改过 HTTPS 内网地址，在客户端同步更新。
6. 若 WAN 主地址采用同域 split DNS 且局域网 TLS 反代在 443 正常工作，实际连接到私网 socket 时也显示「内网」。独立域名优先方案更容易区分候选和回退。若客户端使用代理、VPN、加密 DNS，需保证对应的 LAN 名称可达且不绕行代理。

## 只读检查（请在自己的设备运行）
```sh
docker ps --filter name=homedrop --format '{{.Names}} {{.Ports}}'
curl --fail --max-time 5 http://192.168.100.1:8789/api/v1/health
curl --fail --max-time 8 https://drop.lotus-vienna.com/api/v1/health
# 只有在实际部署 HTTPS LAN 后才运行；请替换示例域名/端口
curl --fail --max-time 8 https://drop-lan.lotus-vienna.com:9443/api/v1/health
```
三次健康响应（在可达时）的 instanceId 应一致。不要加入 -k。健康接口无需设备凭证；勿在日志或聊天中粘贴管理员密码、设备 Token。当前环境不能检查用户 iStoreOS 的 DNS、证书、端口、反代状态，以上生产配置与实机验收标记 NOT TESTED。

## 显示与切换
- 连接指示来源为最近一次实际 health（未注册）或 devices/me（有凭证）读取响应和成功连接的 socket 地址；认证明确拒绝仍可显示网络可达，身份状态独立。私网/回环/链路本地 socket 为「内网」，直连公网或无法证明直接 LAN 的代理连接为「外网」；未收到有效响应时为「未连接」，不保留虚假的当前地址。显示实际使用的 HTTP(S) URL，不展示设备令牌。
- LAN 候选必须通过既有 URL 策略、正常 TLS、真实私网连接及同一 Server instanceId 检查。第一次学习需原主地址成功；身份记录不随路由切换。已知合法主地址的 split DNS 可以直接访问。
- 有效 LAN 探测缓存 20 秒；实际连接失败后的只读身份请求尝试原地址，且短暂缓存回退，之后再探测 LAN；Android 前台 30 秒（待审批10秒）/ Windows 界面10秒刷新连接显示，网络调用耗时会延长更新；打开 App/窗口聚焦触发验证。省电后台没有新增定时心跳。
- 不自动重放无会话 ID 的注册、新建上传等非幂等动作；已有会话及文件留存、完整性校验与 ACK 仍按原协议。不同网络之间已建立的单个下载连接不承诺迁移，既有任务恢复机制负责重试。
- 若内网只有 HTTP 且外网不可达，明确显示「未连接」；这是安全限制，不是故障被掩盖。
