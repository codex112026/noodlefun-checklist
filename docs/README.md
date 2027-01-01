> R5 当前入口见 [构建与验证](../BUILD-VERIFICATION.md)、[接口增量](API-CONTRACT.md) 和 [恢复手册](r5/RECOVERY.md)。下列旧版构建、发布和密钥指令仅供历史追溯。

# HomeDrop 文档索引

## 当前项目入口

- [项目状态](../PROJECT-STATUS.md)：当前 main 源码基线、功能状态、版本和未完成验收。
- [变更日志](../CHANGELOG.md)：按日期记录开发分支、已合并源码变更和正式发布状态。
- [系统架构](ARCHITECTURE.md)：Android、Windows、Server、网络、设备在线、多设备展示和更新架构。
- [API 契约](API-CONTRACT.md)：按当前 Server 路由和处理器整理的接口说明。
- [验收清单](ACCEPTANCE.md)：Server 自动化检查、客户端构建、多设备状态、跨设备联调和部署验收。
- [Universal Device Discovery & Pairing 1.0](UNIVERSAL-DEVICE-DISCOVERY-AND-PAIRING.md)：已确认的全局设备发现、逻辑链接、离线文件队列、24 小时送达后保留及二维码/取件码分享需求；尚未实现。
- [客户端更新与签名](UPDATES.md)：Release 构建、签名材料和服务器更新代理流程。
- [私有更新机制](PRIVATE-UPDATES.md)：私有 GitHub Release 与 Server 缓存设计。
- [发布流程](RELEASES.md)：版本、资产和发布安全要求。
- [文件夹打包发送](../FOLDER-ZIP-SENDING.md)：目录 ZIP 发送说明。
- [Android 客户端](../android/README.md)。
- [Windows 客户端](../windows/README.md)。

## 文档维护原则

1. 当前实现以 GitHub 默认分支源码为准；API 文档必须与当前 Server 路由和测试交叉核对。
2. 功能状态以可验证的代码和测试为依据。未执行的设备联调、构建和生产部署验收不得标记为通过。
3. 每次正式变更更新根目录 CHANGELOG.md；项目基线或状态变化时更新 PROJECT-STATUS.md。
4. 同一主题只维护一份当前主文档。被新实现取代的 Alpha 记录保留在 archive/，不作为当前行为依据。
5. 文档不得包含 Token、密码、私钥、设备凭据、真实文件或生产敏感配置。
6. 文档版本号应记录源码快照；CI 注入版本与本地 fallback 值不同的情况必须明确说明。

## 历史资料

archive/ 保存 Alpha 0.2–0.4 开发记录、旧版 API 快照、旧部署记录和构建排错资料。仅用于追溯，不代表当前功能状态或接口契约。