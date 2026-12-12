# 虚拟打印（android-clodp）

把 Android 设备本身变成一台「虚拟打印机」。其他 App 或网页的打印内容会被它接收，转成 PDF，在本机预览后保存为 PDF 或图片，全程不需要电脑，也不经过任何云端服务。

- 版本：v2.9.3
- 包名：`com.dreamorigin.virtualprint`
- 系统要求：Android 7.0（API 24）及以上
- 技术栈：Kotlin、Jetpack Compose、Material 3

## 功能

| 入口 | 用途 | 实现方式 |
| --- | --- | --- |
| 系统打印 | 在任意 App 的打印面板里选择「虚拟打印（保存为文件）」 | Android 打印服务（`PrintService`） |
| WiFi 打印 | 在打印列表里选择「DSG Virtual Printer」，电脑或其他设备也可以打印到手机 | 内置 IPP 服务器（端口 8636）并用 mDNS 广播 |
| 网页打印 | 依赖 LODOP 打印控件的网页可以直接使用 | 本地服务（端口 8000）提供 `CLodopfuncs.js` 兼容层 |
| 分享 | 打印面板不可用时，把 PDF 或图片「分享」到本应用 | 接收系统的分享 intent |

接收后的操作：

- 预览每一页的内容。
- 保存为一个 PDF 文件。
- 把每一页保存为 PNG 图片。
- 网页打印的内容还可以交给系统打印对话框，发给真实打印机。

## 截图

截图来自较早的 v1.5 / v1.7 版本，界面标题下显示的版本号与当前版本不同，其余界面基本一致。

| 首页（竖屏） | 首页（横屏） |
| --- | --- |
| ![首页竖屏](source/screenshots/tablet_home.png) | ![首页横屏](source/screenshots/tablet_home_landscape.png) |

| 预览（竖屏） | 预览（横屏） |
| --- | --- |
| ![预览竖屏](source/screenshots/tablet_preview_portrait.png) | ![预览横屏](source/screenshots/tablet_preview_landscape.png) |

## 使用方法

1. 安装并打开应用，允许发送通知。
2. 在系统的「设置 → 打印」里启用「虚拟打印服务」。应用首页有跳转按钮。
3. 按需开启两个权限，否则部分功能只能通过通知栏使用：
   - 「显示在其他应用上层」：打印完成后自动弹出预览。
   - 电池优化白名单：避免系统在打印过程中冻结应用。
4. 在任意 App 中选择打印，打印机选「虚拟打印（保存为文件）」或「DSG Virtual Printer」。
5. 在弹出的预览里选择保存为 PDF 或图片。

网页打印需要保持首页的「网页打印（LODOP）」开关开启，然后在设备的浏览器里打开使用 LODOP 的网页并点击打印。可以在浏览器里打开 `http://localhost:8000/` 做一次自检。

## 编译

工程位于 `source` 目录。

- 用 Android Studio 打开 `source` 目录，等待同步完成后直接运行。
- 或者用命令行：

```powershell
cd source
.\gradlew.bat assembleDebug
```

需要 JDK 17 或更高版本（已在 JDK 21 上验证）以及包含 API 34 的 Android SDK。产物位于 `source/app/build/outputs/apk/debug/app-debug.apk`。

## 已知限制

- 通过 WiFi 打印进来的内容只有 PDF 能直接预览，图片格式只保存不预览。
- 网页打印的条码只支持 Code 39，其他类型显示为占位框。
- 部分厂商系统会在打印过程中冻结应用，需要手动设置后台运行权限。
- 网页打印中使用 `ADD_PRINT_URL` 嵌入的网页内容，在导出 PDF 时可能无法显示。

## 目录结构

```
source/app/src/main
├── AndroidManifest.xml
├── assets/            网页打印兼容层脚本和内置字体
├── java/com/dreamorigin/virtualprint
│   ├── print/        四个后台服务（核心逻辑）
│   ├── ui/           界面
│   ├── data/         打印任务的模型与存储
│   └── util/         PDF 处理、保存、通知、日志
└── res/              资源文件
```

更详细的架构说明、类与函数说明见 [CODE_WIKI.md](CODE_WIKI.md)。
