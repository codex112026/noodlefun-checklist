# Alpha 0.2.6 — 分享面板 Direct Share（仅 Android）

- 新增 Direct Share 目标：App 启动时发布一个"HomeDrop"分享快捷方式（`res/xml/shortcuts.xml` + `ShareShortcut.kt`），
  让 HomeDrop 出现在系统分享面板顶部那一排（和最近聊天对象同一排），而不只是在底部的 App 列表里。
- 每次通过该入口分享，会调用 `reportShortcutUsed`，系统据此提高它的排序。
- 需要 Android 10+（API 29）；更低版本不受影响，仍可从普通 App 列表分享。
- 系统决定最终顺序：使用越多越靠前，不能保证固定第一。App 列表的排序同样由系统按使用频率决定，App 无法强行置顶。
- 只改了 Android；Windows 保持 0.2.5。
