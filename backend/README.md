# 2026-12-31 独立审核安全补丁

- Worker D1 migration 0008 将当前未撤销设备保留为已批准；新设备仅凭邮箱可提交申请，不能读取/写入业务数据。管理员在 Geräte 核对手机显示的设备 ID 后批准；随后手机点击检查授权。HomeDrop 应用接入仍需独立一次授权。旧 APK 新注册不会得到权限；请先部署升级 Worker、再安装本轮新 APK。已激活设备保留。
- 管理会话变为服务器侧可撤销的 12 小时随机会话（数据库只存哈希）；现有旧 Cookie 需重新登录一次；退出后旧 Cookie 不可重放。登录/激活使用原子限速。
- 撤销已接入设备时冻结 HomeDrop 凭证分发。管理员必须在 HomeDrop 轮换同一应用 Token，再在本后台保存新 Token。保存验证新 Token 可用、旧 Token 被拒绝；其他批准设备自动同步。旧凭证在 HomeDrop 真正轮换之前仍可能被持有者使用，后台撤销本身不能远程作废一个共享 Token。
- Android Worker 每次上传运行先取得新配置，绝不因 Checkliste 后台不可用而继续使用旧缓存凭证；离线保留任务。新保存 PDF/手动同步触发新的工作，不取消正在上传的任务，串行 mutex 防止重复，失败退避从 1 分钟开始；系统后台维护周期调整为 30 分钟，实际执行时间受 Android 系统约束。
- 已隔离或旧身份正式单据可见、手动恢复，同目标且 spool 摘要一致时保留原任务 ID。无法证明旧目标或已损坏时保留原件，可打开原 PDF；不能自动跨身份发送。测试 PDF 新增 TEST_ 前缀和专属目录，不迁移旧文件；导入 PDF 渲染限尺寸首页 OCR，失败保留手填。
- 已有 D1 数据升级前导出备份；迁移是增量、不删除数据。正式部署仍按原工作流，由项目负责人授权。部署新 Worker 后旧管理 Cookie 失效一次。回滚程序须同时考虑 0008 中新增批准/会话状态，不应回退到自动审批代码；先备份和核对。
- 原始 UI 基准见 docs/design/NOODLE FUN 管理后台（演示）.html SHA256 f176841f1e375ee6f59005063705e97bf01d03c93dcb96a4cb26f97feb6a1811；上一轮实现参考 Checkliste-Admin-Preview.html SHA256 77357c56724874ed42c0a89986f0636603c35945cd2629289a787540df5b9c2d。两者不同，不能声称逐项视觉一致，真实浏览器和设计复核仍需验收。

# NF Checkliste – Backend (Web-Verwaltung + Synchronisierung)

Cloudflare Worker + D1 (Datenbank) + R2 (Dateien). Läuft ohne Server, Kosten im kostenlosen Rahmen für diesen Umfang.
部署在 Cloudflare 上，不需要自己的服务器。

## Was es kann (Stand jetzt)
- **Synchronisierung** mit der Handy-App: Einträge (inkl. Unterschriften), Listen (Reinigungsplan, Getränke, Geräte, Leuchten) und Monats-PDFs.
- **Web-Verwaltung** (Passwort-Login): Einträge ansehen/löschen, Listen hinzufügen/ändern/löschen, Monats-PDFs ansehen/löschen, E-Mail-Adressen freigeben/deaktivieren sowie Geräte aktivieren/sperren.
- Löschungen im Web (Einträge, Listen, Archiv-PDFs) werden beim nächsten Abgleich auf die Geräte übertragen.
- **Noch nicht:** Formulare im Web ausfüllen und PDF im Browser exportieren (nächster Schritt).

## Einrichtung (einmalig)

### 1. Cloudflare: Datenbank und Speicher anlegen (EU)
Im Cloudflare-Dashboard (oder mit `wrangler`):
1. **Workers & Pages → D1 → Create database**: Name `nf-checklist`, Standort **Western Europe**. Die angezeigte **Database ID** kopieren.
2. **R2 → Create bucket**: Name `nf-checklist-files`, Standort **Europe**.
   （D1 / R2 请选欧洲区域；记录里有员工姓名和签名，属于个人数据。）

### 2. GitHub: Variable und Secrets (Repo → Settings → Secrets and variables → Actions)
| Typ | Name | Inhalt |
|---|---|---|
| Variable | `D1_DATABASE_ID` | die Database ID aus Schritt 1 |
| Secret | `ADMIN_PASSWORD` | Passwort für die Web-Verwaltung (lang wählen, z. B. 16+ Zeichen) |
| Secret | `SESSION_SECRET` | beliebige lange Zufallszeichenkette (40+ Zeichen) |
| Secret | `CLOUDFLARE_API_TOKEN` | API-Token mit Rechten: Workers Scripts: Edit, D1: Edit, Workers R2 Storage: Edit |
| Secret | `CLOUDFLARE_ACCOUNT_ID` | Account-ID |

### 3. Veröffentlichen
Änderungen in `backend/` auf `main` pushen (oder in GitHub: Actions → *Deploy Backend* → Run workflow).
Der Workflow führt die Tests aus, legt die Tabellen an und veröffentlicht den Worker.
Adresse: `https://nf-checklist.<dein-account>.workers.dev` (steht im Log). Eine eigene Domain, z. B. `checkliste.deine-domain.at`, kann man im Cloudflare-Dashboard beim Worker unter *Settings → Domains & Routes* hinzufügen.

### 4. Gerät aktivieren
1. Web-Verwaltung öffnen, mit dem Passwort anmelden → Tab **E-Mail-Freigabe** → autorisierte E-Mail-Adresse hinzufügen.
2. In der App: **Einstellungen → Synchronisierung** → Server-Adresse, exakt passende E-Mail-Adresse und Gerätename eingeben → *Aktivieren*. Es werden keine E-Mails oder Codes versendet.
3. Fertig. Die App gleicht danach automatisch ab (beim Öffnen und kurz nach jeder Änderung).

E-Mail-Adressen werden nach Entfernen äußerer Leerzeichen exakt und **case-sensitiv** verglichen. Das Deaktivieren/Löschen einer E-Mail sperrt alle zugehörigen Geräte sofort für weitere Synchronisierung. Einzelne Geräte können zusätzlich im Tab **Geräte** gesperrt werden.

## Sicherheit
- Passwort nur als Secret im Worker, Session-Cookie (HttpOnly, Secure, SameSite=Strict, 12 h), Sperre nach 10 Fehlversuchen.
- Handy-Geräte nutzen einen eigenen Token (nur als Hash gespeichert); in der Verwaltung jederzeit sperrbar. Die Geräteautorisierung wird bei jedem Sync gegen die aktive E-Mail-Freigabe geprüft.
- Alle Verbindungen nur über https.

## Tests lokal
`cd backend && node --no-warnings test/run.mjs` (Node 22). Prüft Login, Kopplung, Abgleich, Konflikte, Löschungen, Archiv, Sperre.


## PDF-Export (Admin)
Die Verwaltung enthält einen PDF-Export mit Filter nach E-Mail-Adresse, Formular und Datumsbereich. Die Ausgabe erfolgt über den Browser-Druckdialog (als PDF speichern oder drucken). Administrator-Exporte sind nicht durch Geräteberechtigungen eingeschränkt.
