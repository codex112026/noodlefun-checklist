# Checkliste Android · UI 文字精简核查
2026-12-31 · 本次仅针对批准的 22 项；原 UI、数据规则及业务操作不变。不单独构建 APK。

## 实际删除
|编号|页面|原文字（德语 · 中文）|处理|
|---|---|---|---|
|D01|显示/隐藏表格|Nicht benötigte Tabellen auf der Startseite ausblenden. · 隐藏不需要的表格。|删除整段 Text|
|D02|饮料进货|Gelieferte Flaschen eintragen. · 填写本次到货的瓶数。|该模式不渲染说明|
|D03|PDF 导出|Wird erstellt … · 正在生成…|删除重复状态行及开始生成 Toast（PDF wird erstellt … · 正在生成PDF…）；保留生成按钮状态、禁用、错误及完成提示|
|D04|手动 PDF 归档|Jederzeit löschbar. · 可随时删除。|删除说明，保留删除按钮和确认|
|D05|信息页测试模式|测试阶段的数据仅保存在本机，不会同步到中央数据库。|去除页内重复；保留 S15 完整隔离说明及全局醒目标记|
|D06|清洁项目详情|Keine Angaben hinterlegt. · 未填写说明。|无内容则不渲染详情容器，避免空卡；有内容照常展示|

## 实际精简文本
|编号|德语|中文|
|---|---|---|
|S01|Deaktivierte Einträge bleiben im Verlauf.|停用不影响历史记录。|
|S02|Aufgaben nach Häufigkeit verwalten.|按周期管理项目。|
|S03|Ohne Häufigkeit keine Anzeige in der Checkliste.|未设置周期的项目不参与检查。|
|S04|Eigenverbrauch und Gratisgetränke, keine Verkäufe.|仅自饮及赠饮，不含销售。|
|S05|Richtwert ohne Kassenverkäufe. Bitte nachzählen und korrigieren.|参考库存不含销售扣减，请实际盘点并修正。|
|S06|Getränkeliste bearbeiten|编辑饮料列表|
|S07|Alle 8 Kontrollpunkte laut Plan prüfen.|按平面图检查全部8个点位。|
|S08|Alle Maßnahmen erledigt. Änderungen im Verlauf.|措施已完成，可在历史记录中修改。|
|S09|Änderungen werden vermerkt.|修改会被记录。另保留记录总数。|
|S10|Automatisch beim ersten App-Start nach Monatsende. Nicht löschbar.|月末后首次打开自动生成，不可删除。指 App 中的自动归档。|
|S11|Aktiviert · Offline nutzbar · Automatische Synchronisierung.|已激活 · 支持离线 · 自动同步。测试模式不显示该正式同步说明；服务器地址、同步时间、手动同步及错误反馈保留。|
|S12|Freigegebene E-Mail-Adresse eingeben. Kein Bestätigungscode erforderlich. Gerätefreigabe durch den Administrator nötig.|输入授权邮箱，无需验证码，仍须管理员批准设备。不能因精简误示邮箱即获授权。|
|S13|Groß-/Kleinschreibung beachten.|注意区分大小写。代码仍去除首尾空格。|
|S14|Lokal gespeichert, Synchronisierung nach Berechtigung.|本地保存，按权限同步。仅非测试模式|
|S15|Testdaten bleiben lokal, ohne Zugriff auf die zentrale Datenbank. Kein automatischer Upload nach Testende.|测试数据仅保存在本机，不读写中央数据库，退出测试后也不会自动上传。|
|S16|Keine sichtbaren Tabellen. Einstellungen → Tabellen einblenden.|表格已隐藏，可在设置中恢复。|

## 其他待确认建议（没有修改）
|页面|原文|建议|理由|
|---|---|---|---|
|PDF 归档卡片|Öffnen / Teilen / Löschen + 单独一行“打开 / 分享 / 删除”|将中德语合并进各按钮，取消独立说明行|对应操作重复；需实际窄屏测试，避免双语超宽|
|清洁计划管理的列表|Methode nicht festgelegt|在不需要强调缺失方法时隐藏；涉及具体清洁要求的页面继续提示|空值占据一行，但清洁方法缺失可能影响安全，须确认|
|进货表输入框|Bitte eingeben · 请输入|已有明确标题时省略重复占位文字|操作可由控件标签表达；必要必填提示和验收错误照旧|
|历史记录的收起卡片|Antippen: Details · 点击查看详情；长按: Bearbeiten · 长按修改|如以后提供显式编辑入口，可缩短操作说明；本轮保留|长按入口目前不明显，不能直接删除|
|信息页|NF 检查表|如产品标识由页面抬头完整表达，可合并；本轮保留|身份信息不是必然冗余|

## 文件及验证
11 个 Kotlin UI 文件：ModuleScreens、GetraenkeScreen、ExportScreen、ArchiveScreen、ReinigungScreen、SettingsScreens、PestScreens、HistoryScreen、SyncScreen、InfoScreen、HomeScreen。使用既有中德双语内联文案，不新增资源机制或依赖。业务代码、数据库、API、签名和构建方式没有因文字任务而改变；同一候选包内先前独立安全修复另见 REVIEW-R2.md 与外层报告。
- 静态：检查 D/S 项存在性、旧重复文字删除、保留 UI 操作和测试隔离条件、文件差异与无关安全界面。详细证据见外层 test-evidence/checkliste-ui-text.txt。
- 食品安全、温度、出货验收、虫害异常、紧急灯电路/充电、签名、OCR、不可逆操作提示不在本任务改动范围。实际布局、截断、不同屏幕/语言、填写、打印、发送、扫描及同步：NOT TESTED（无完整新 APK；本次不触发额外构建）。

### D03 复审补充
仅删除 AppViewModel.createPdfs 的开始生成 Toast；原 11 个界面文件无需再改，新增一个 UI ViewModel 文案调整。按钮、重复提交防护、成功/失败提示及 PDF 业务逻辑均原样保留。静态差异检查通过，无额外 Gradle 构建，实机 NOT TESTED。纳入下一轮统一离线交付。
