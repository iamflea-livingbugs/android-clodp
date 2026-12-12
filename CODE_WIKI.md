# Code Wiki · 虚拟打印（android-clodp）

> 适用版本：`versionName 2.9.3`（`versionCode 22`）
> 生成依据：对仓库全部源码的静态阅读；`assembleDebug` 已在本机编译通过并产出 APK，未在真机上安装运行。
> 仓库根目录不是 Git 仓库（无 `.git`），没有历史记录可参考。

---

## 目录

1. [项目概览](#1-项目概览)
2. [仓库结构](#2-仓库结构)
3. [整体架构](#3-整体架构)
4. [模块职责](#4-模块职责)
5. [关键类与函数说明](#5-关键类与函数说明)
6. [数据模型与存储](#6-数据模型与存储)
7. [依赖关系](#7-依赖关系)
8. [权限与系统入口](#8-权限与系统入口)
9. [运行方式](#9-运行方式)
10. [日志与排错](#10-日志与排错)
11. [已知问题与注意事项](#11-已知问题与注意事项)

---

## 1. 项目概览

| 项目 | 内容 |
| --- | --- |
| 名称 | 虚拟打印（工程名 `VirtualPrint`） |
| 包名 / applicationId | `com.dreamorigin.virtualprint` |
| 形态 | 单模块 Android App（`source/app`），Kotlin + Jetpack Compose |
| 一句话定位 | 把 Android 设备本身变成一台「虚拟打印机」：拦截打印内容，转成 PDF，在本机预览后保存为 PDF 或 PNG |
| 最低 / 目标 / 编译 SDK | minSdk 24 / targetSdk 34 / compileSdk 34 |
| 构建工具链 | AGP 8.5.2、Kotlin 1.9.24、Gradle 8.7、JDK 17 |
| 体积主要来源 | 两个内置中文字体（`SIMSUN.woff2` 6.1 MB、`STXIHEI.woff2` 4.9 MB） |

核心思路：不依赖任何电脑或云端服务，所有收发都在手机本地完成。

---

## 2. 仓库结构

```
android-clodp/
├── CODE_WIKI.md                  ← 本文档
├── .gitignore
├── source/                       ← Android 工程（用 Android Studio 打开这一层）
│   ├── settings.gradle.kts        仅 :app 一个模块，使用阿里云镜像
│   ├── build.gradle.kts          声明插件版本
│   ├── gradle.properties         构建内存、AndroidX 等开关
│   ├── gradle/wrapper/           Gradle 8.7
│   ├── gradlew / gradlew.bat
│   └── app/
│       ├── build.gradle.kts
│       ├── proguard-rules.pro     （空）
│       └── src/main/
│           ├── AndroidManifest.xml
│           ├── assets/
│           │   ├── lodop_shim.js          LODOP 兼容层（22 KB）
│           │   └── fonts/                宋体、华文细黑（woff2）
│           ├── java/com/dreamorigin/virtualprint/
│           │   ├── MainActivity.kt
│           │   ├── print/     4 个 Service（核心逻辑）
│           │   ├── ui/       3 个 Activity + Compose 界面
│           │   ├── data/      任务模型与持久化
│           │   └── util/      PDF、保存、通知、日志工具
│           └── res/           图标、字符串、主题、打印服务声明
```

---

## 3. 整体架构

### 3.1 分层

| 层 | 包 | 职责 |
| --- | --- | --- |
| 入口 / 界面 | `MainActivity`、`ui/` | 首页开关与任务列表、PDF 预览、LODOP 页面预览、分享接收 |
| 服务（核心） | `print/` | 四条打印通道的服务端实现与保活 |
| 数据 | `data/` | `PrintTask`（PDF 任务）与 `LodopJob`（网页页面任务）的模型、存取 |
| 工具 | `util/` | PDF 渲染/生成/送印、文件保存、通知、日志 |
| Web 资产 | `assets/lodop_shim.js` | 运行在网页里的 LODOP API 替代实现 |

如果用 Web 开发来类比：`ui/` 是视图层，`print/` 里两个带 `ServerSocket` 的 Service 相当于跑在手机上的本地 Node 服务（端口 8000 和 8636），`data/` 相当于用 SharedPreferences 实现的简易 localStorage，`lodop_shim.js` 则是注入到第三方网页的 SDK 替身。

### 3.2 四条内容入口

```mermaid
flowchart LR
    subgraph IN[内容来源]
        A1[任意 App 调用系统打印]
        A2[本机或局域网设备<br/>经 WiFi 打印到 IPP 打印机]
        A3[浏览器网页调用 LODOP]
        A4[其他 App 分享 PDF / 图片]
    end

    subgraph SVC[服务层]
        S1[VirtualPrintService<br/>系统 PrintService]
        S2[IppPrinterService<br/>:8636 + mDNS]
        S3[LodopBridgeService<br/>:8000 + lodop_shim.js]
    end

    subgraph UI[界面层]
        P1[PreviewActivity<br/>PDF 预览]
        P2[LodopPreviewActivity<br/>HTML 预览]
    end

    subgraph OUT[输出]
        O1[保存为 PDF]
        O2[保存为 PNG]
        O3[交给系统打印]
    end

    A1 --> S1
    A2 --> S2
    A3 --> S3
    S1 -->|cache/jobs/*.pdf| P1
    S2 -->|cache/jobs/*.pdf 等| P1
    S3 -->|cache/lodop/*.json| P2
    A4 --> ShareReceiverActivity -->|cache/shared/*.pdf| P1
    P1 --> O1
    P1 --> O2
    P2 --> O1
    P2 --> O2
    P2 --> O3
    O3 -.被 S1 或 S2 接住后.-> P1
```

四条入口存在的理由各不相同（来自源码注释）：

- **系统 PrintService**：标准入口，但部分厂商系统（ColorOS、荣耀等）不查询第三方打印服务。
- **IPP 伪装打印机**：用 mDNS 广播成一台 WiFi 打印机，绕过上面这个限制，同时让电脑/其他设备也能打印到手机。
- **LODOP 桥**：很多业务网页依赖 Windows 上的 LODOP 打印控件（从 `http://localhost:8000/CLodopfuncs.js` 加载），在手机上会提示「本机未安装 Lodop 控件」。此通道在手机本地提供该脚本和接收端。
- **分享接收**：系统打印面板完全不可用时的兜底入口。

### 3.3 关键流程一：系统打印通道

```mermaid
sequenceDiagram
    participant U as 用户 / 打印 App
    participant PS as 系统 PrintManager
    participant V as VirtualPrintService
    participant K as PrintKeepAliveService
    participant S as PrintTaskStore
    participant P as PreviewActivity

    U->>PS: 选择「虚拟打印（保存为文件）」
    PS->>V: onConnected()
    V->>K: start()（前台保活，120 秒超时）
    PS->>V: onPrintJobQueued(job)
    Note over V: 主线程：job.start() → 取 document.data
    Note over V: 子线程：复制到 cache/jobs/job_<时间戳>.pdf
    V->>S: add(task)
    V->>V: 主线程：job.complete()
    alt 已授予悬浮窗权限
        V->>P: startActivity（自动弹出）
    else 未授权
        V->>U: 仅发通知，点击通知打开预览
    end
    V->>K: stop()
```

### 3.4 关键流程二：IPP 通道

```mermaid
sequenceDiagram
    participant D as 打印发起端（本机 / 电脑）
    participant N as NsdManager (mDNS)
    participant I as IppPrinterService
    participant P as PreviewActivity

    I->>N: registerService(_ipp._tcp, 端口 8636)
    D->>N: 发现「DSG Virtual Printer」
    D->>I: Get-Printer-Attributes (0x000B)
    I-->>D: 打印机属性（PDF/URF/JPEG、A4、300dpi…）
    D->>I: Print-Job (0x0002) 或 Send-Document (0x0006)，带文档体
    I->>I: 按魔数识别格式 → 写入 cache/jobs/
    I-->>D: job-id + job-state=9（已完成）
    I->>P: PDF 直接弹预览；其他格式只发通知
```

### 3.5 关键流程三：LODOP 网页打印通道

```mermaid
sequenceDiagram
    participant W as 浏览器中的业务网页
    participant J as lodop_shim.js
    participant B as LodopBridgeService
    participant L as LodopPreviewActivity
    participant R as LodopPdf

    W->>B: GET http://localhost:8000/CLodopfuncs.js
    B-->>W: assets/lodop_shim.js
    W->>J: LODOP.PRINT_INIT / ADD_PRINT_TEXT / …
    J->>J: 指令累积为 items，并逐条 POST /lodop/log
    W->>J: PREVIEW() 或 PRINT()
    J->>J: flushPage()：items → 整页 HTML
    J->>B: POST /lodop/capture {name, pages[], calls[]}
    B->>B: LodopJobStore.save() → cache/lodop/job_*.json
    B->>L: 打开预览（失败则显示悬浮条 + 发通知）
    L->>R: 用户点击保存/打印时，离屏 WebView 逐页截图 → PDF
```

---

## 4. 模块职责

### 4.1 `print/` —— 服务层

| 类 | 类型 | 职责 |
| --- | --- | --- |
| `VirtualPrintService` | 系统 `PrintService` | 向系统注册一台虚拟打印机，接收系统渲染好的 PDF |
| `PrintKeepAliveService` | 前台 Service | 打印流程期间保活进程，防止厂商系统在交付前冻结服务 |
| `IppPrinterService` | 前台 Service | mDNS 广播 + 最小 IPP 服务器（端口 8636），把手机伪装成网络打印机 |
| `LodopBridgeService` | 前台 Service | 本地 HTTP 服务（端口 8000）：分发兼容层脚本、字体，接收网页打印内容 |

### 4.2 `ui/` —— 界面层

| 类 | 类型 | 职责 |
| --- | --- | --- |
| `HomeScreen` | Composable | 首页：使用步骤、通道开关、权限引导、最近任务列表 |
| `PreviewActivity` | Activity + Compose | PDF 预览：竖屏连续滚动、横屏（≥600dp）左侧页索引 + 单页大图；保存 PDF / PNG |
| `LodopPreviewActivity` | Activity + Compose | 网页打印预览：每页用 `WebView` 渲染 HTML；保存 PDF / PNG / 送系统打印 |
| `ShareReceiverActivity` | 透明 Activity | 接收 `ACTION_SEND` 的 PDF / 图片，转成 `PrintTask` 后跳到 `PreviewActivity` |
| `theme/Theme.kt` | Composable | Material 3 亮/暗配色（绿色主色） |

### 4.3 `data/` —— 数据层

| 类 | 职责 |
| --- | --- |
| `PrintTask` / `PrintTaskStore` | 一次已接收的 PDF 任务；记录持久化在 SharedPreferences `print_tasks` |
| `LodopPage` / `LodopJob` / `LodopJobStore` | 网页打印的一页 / 一个任务；以 JSON 文件形式存放在 `cache/lodop/` |

### 4.4 `util/` —— 工具层

| 类 | 职责 |
| --- | --- |
| `PdfRender` | 用 `PdfRenderer` 读 PDF：页数、单页转 Bitmap |
| `LodopPdf` | 用离屏 `WebView` 把 `LodopJob` 的每一页画成 PDF |
| `PdfPrint` | 用 `PrintManager` 把现成 PDF 交给系统打印对话框 |
| `FileSaver` | 写出 PDF（`CreateDocument`）或逐页 PNG（`OpenDocumentTree`） |
| `Notifier` | 三个通知：内容就绪、网页打印就绪、已保存 |
| `PrintLog` | 把关键步骤追加到 `cache/print.log` |

---

## 5. 关键类与函数说明

### 5.1 `MainActivity`（[MainActivity.kt](source/app/src/main/java/com/dreamorigin/virtualprint/MainActivity.kt)）

| 成员 | 说明 |
| --- | --- |
| `onCreate()` | 设置 Compose 内容为 `VirtualPrintTheme { HomeScreen() }`；Android 13+ 请求通知权限；若开关为开则启动 IPP 与 LODOP 两个服务 |

### 5.2 `VirtualPrintService`（[VirtualPrintService.kt](source/app/src/main/java/com/dreamorigin/virtualprint/print/VirtualPrintService.kt)）

| 成员 | 行 | 说明 |
| --- | --- | --- |
| `onConnected()` | 40 | 服务被系统绑定：写日志并启动保活服务 |
| `onCreatePrinterDiscoverySession()` | 51 | 返回一个发现会话，在任何回调里都调用 `publishPrinter()` 上报打印机 |
| `publishPrinter()` | 79 | 声明打印机能力：仅彩色、无边距、A4、300 dpi。打印机 ID 为 `virtual_print`，名称取 `R.string.printer_name` |
| `onRequestCancelPrintJob()` | 109 | 直接 `printJob.cancel()` |
| `onPrintJobQueued()` | 113 | 核心入口，见下 |

`onPrintJobQueued()` 的线程约束（源码注释明确说明）：

1. **主线程**：`printJob.start()` → 读取 `printJob.document.data`（`ParcelFileDescriptor`）与 `printJob.info.label`。
2. **子线程**：把描述符内容复制到 `cache/jobs/job_<时间戳>.pdf`，写入 `PrintTaskStore`。
3. **切回主线程**：`printJob.complete()` 或 `printJob.fail()`，否则任务会一直停在「正在打印」。
4. 收尾：有悬浮窗权限时打开 `PreviewActivity`；发通知；停止保活服务。

### 5.3 `PrintKeepAliveService`（[PrintKeepAliveService.kt](source/app/src/main/java/com/dreamorigin/virtualprint/print/PrintKeepAliveService.kt))

| 成员 | 说明 |
| --- | --- |
| `start()` / `stop()` | 伴生对象提供的静态入口，失败只记日志不抛异常 |
| `onCreate()` | 创建低优先级通知渠道 `print_keepalive`，`startForeground()`，并排一个 120 秒后 `stopSelf()` 的定时任务 |
| `onStartCommand()` | 每次启动都重置 120 秒定时；返回 `START_NOT_STICKY` |

### 5.4 `IppPrinterService`（[IppPrinterService.kt](source/app/src/main/java/com/dreamorigin/virtualprint/print/IppPrinterService.kt)）

常量：端口 `8636`，服务名与机型均为 `DSG Virtual Printer`，UUID 固定为 `00000001-0000-1000-8000-aabbccddeeff`（mDNS TXT 的 `UUID` 与 IPP 的 `printer-uuid` 必须一致，否则 OPPO 会丢弃该打印机）。

| 成员 | 行 | 说明 |
| --- | --- | --- |
| `isEnabled()` / `start()` / `stop()` | 60–84 | 开关持久化在 SharedPreferences `ipp_printer` 的 `enabled` 键，**默认开启** |
| `onCreate()` | 100 | 前台通知 → `startServer()` → `registerMdns()` |
| `onStartCommand()` | 108 | 返回 `START_STICKY`；服务被杀后重启时补启动服务器与广播 |
| `registerMdns()` | 133 | 用 `NsdManager` 注册 `_ipp._tcp.`，TXT 记录模拟一台 Mopria 打印机；注册失败 3 秒后重试 |
| `startServer()` | 195 | 绑定 `0.0.0.0:8636`，每个连接开一个守护线程 `ipp-client` |
| `handleClient()` | 226 | 解析 HTTP 头，处理 `Expect: 100-continue` 与 chunked 编码，取出请求体后交给 `buildResponse()`，以 `application/ipp` 回复 |
| `buildResponse()` | 344 | 按操作码分发，见下表 |
| `findDocumentOffset()` | 387 | 在 IPP 报文中找到 `0x03`（属性结束标记），其后即文档内容 |
| `findAttribute()` | 407 | 在属性区按名称查找属性值（如 `job-name`） |
| `printerAttributesGroup()` | 488 | 构造打印机属性响应：共 75 个属性值（纸张、分辨率、双面、色彩、缩放、支持的操作等） |
| `buildGetPrinterAttributes()` | 578 | 组装 Get-Printer-Attributes 的完整响应 |
| `buildJobResponse()` | 595 | 组装 Create-Job / Print-Job / Get-Job-Attributes 的响应 |
| `deliverDocument()` | 622 | 保存文档并触发预览，见下 |
| `localIp()` | 676 | 遍历网卡找第一个站点本地 IPv4 地址，找不到返回 `127.0.0.1` |
| `IppPrinterState` | 720 | 同文件内的 `object`，用 Compose 可观察状态 `running` / `address` 供首页读取 |

支持的操作码：

| 操作码 | IPP 操作 | 处理方式 |
| --- | --- | --- |
| `0x0002` | Print-Job | 生成 job-id，取 `job-name`，提取文档并 `deliverDocument()` |
| `0x0004` | Validate-Job | 返回成功 |
| `0x0005` | Create-Job | 生成 job-id |
| `0x0006` | Send-Document | 同 Print-Job |
| `0x0009` | Get-Job-Attributes | 返回 `job-state = 9`（已完成） |
| `0x000A` | Get-Jobs | 同上 |
| `0x000B` | Get-Printer-Attributes | 返回完整打印机属性 |
| 其他 | — | 返回通用成功 |

`deliverDocument()` 按文件头识别格式：`%PDF` → pdf，`UNIRAST\0` → urf，`FF D8` → jpg，`89 50` → png，其余为 bin。只有 PDF 会弹预览，其他格式只保存并发一条通知。

### 5.5 `LodopBridgeService`（[LodopBridgeService.kt](source/app/src/main/java/com/dreamorigin/virtualprint/print/LodopBridgeService.kt)）

常量：端口 `8000`，开关存在 SharedPreferences `lodop_bridge`，默认开启。同文件还有供界面观察的 `object LodopBridgeState`（`running`、`error`、`lastJobName`）。

| 成员 | 行 | 说明 |
| --- | --- | --- |
| `dismissBanner()` | 92 | 供预览页调用的静态方法，用于收起悬浮提示条 |
| `startServer()` | 147 | 分别在 `127.0.0.1` 与 `::1` 上监听 8000；全部失败则置 `error = "端口 8000 被占用"` |
| `acceptLoop()` | 181 | 接受连接，每连接一个线程 `lodop-http` |
| `handleClient()` | 192 | 解析请求行与头，读取 body，按路径路由 |
| `handleCapture()` | 273 | 保存任务 → 回 `ok` → 发通知 → 尝试打开 `LodopPreviewActivity`，并显示悬浮提示条 |
| `showReadyBanner()` / `dismissBanner()` | 300 / 352 | 用 `WindowManager` 添加/移除一个顶部悬浮 `TextView`，12 秒后自动消失，需要悬浮窗权限 |
| `loadShim()` / `loadFont()` | 362 / 371 | 读取 assets；字体名用正则 `[A-Za-z0-9_.-]+` 校验，结果缓存在内存 |
| `appendCallLog()` / `readCallLog()` | 384 / 392 | 读写 `cache/lodop_calls.log`（超过 512 KB 清空，最多返回最后 800 行） |
| `statusPage()` | 401 | 返回内嵌的自检网页，含「测试打印」按钮 |

HTTP 路由（所有响应都带 `Access-Control-Allow-Origin: *`）：

| 方法 | 路径 | 作用 |
| --- | --- | --- |
| GET | `/CLodopfuncs.js`（不区分大小写） | 返回 `lodop_shim.js` |
| POST | `/lodop/capture` | 接收打印任务 JSON |
| GET / POST | `/lodop/log` | 读取 / 追加指令日志 |
| GET | `/` 或 `/status` | 自检状态页 |
| GET | `/fonts/<文件名>` | 返回 woff2 字体 |
| OPTIONS | 任意 | 204，用于跨域预检 |
| 其他 | — | 404 |

### 5.6 `lodop_shim.js`（[lodop_shim.js](source/app/src/main/assets/lodop_shim.js)）

运行在业务网页里的 LODOP 替代实现，对外暴露 `window.LODOP`、`CLODOP`、`CLODOP_OB`、`getCLodop()`，版本号伪装为 `6.6.1.0`。

| 函数 | 行 | 说明 |
| --- | --- | --- |
| `createJob()` | 56 | 新建任务：默认 A4（210×297 mm）、纵向、空 `items`、空 `style` |
| `addItem()` | 76 | 向当前任务追加一个打印对象，返回其序号 |
| `len()` | 98 | 尺寸参数转 CSS 长度：纯数字按 `px`，带单位原样保留，无法解析返回 `0` |
| `mmValue()` | 111 | 页面尺寸参数转毫米：纯数字按 LODOP 约定的 0.1 mm，带 `mm/cm/in/pt/px` 按单位换算 |
| `styleCss()` | 139 | 把 `SET_PRINT_STYLE` 设置的字体、加粗、斜体、下划线、颜色、对齐等转成 CSS |
| `code39Html()` | 200 | 用 flex 布局手绘 Code 39 条码；其他条码类型只显示占位框 |
| `lineCss()` | 219 | 把两点确定的直线换算为「旋转后的矩形」CSS |
| `renderItem()` | 257 | 把单个对象渲染成 HTML：`line`、`rect`、`text`、`image`、`ellipse`、`barcode`，其余（`htm`/`table`）原样插入 HTML |
| `buildPageHtml()` | 300 | 合成一页完整 HTML，内联 `@font-face`（指向 `localhost:8000/fonts/`）与 `@page` |
| `flushPage()` | 318 | 把当前 `items` 结算成一页；纵向参数为 2 且宽小于高时交换宽高 |
| `capture()` | 335 | `PREVIEW`/`PRINT`/`PRINT_DESIGN` 的统一出口：结算最后一页，POST 到 `/lodop/capture`，清空任务 |
| `API` | 370 | 兼容的方法表，见下 |
| `Proxy` 兜底 | 565 | 未实现的方法不会报错：记一条 `unknown` 日志并返回 `0` |

兼容的指令分三类：

- **真正实现**：`PRINT_INIT`、`PRINT_INITA`、`SET_PRINT_PAGESIZE`、`NEWPAGE`、`NEWPAGEA`、`SET_PRINT_STYLE`、`SET_PRINT_STYLEA`、`ADD_PRINT_TEXT`、`ADD_PRINT_HTM`、`ADD_PRINT_TABLE`、`ADD_PRINT_URL`、`ADD_PRINT_IMAGE`、`ADD_PRINT_ELLIPSE`、`ADD_PRINT_BARCODE`、`ADD_PRINT_LINE`、`ADD_PRINT_RECT`、`ADD_PRINT_SHAPE`、`PREVIEW`、`PRINT`、`PRINT_DESIGN`、`SET_PRINT_COPIES`、`GET_PRINT_COPIES`。
- **返回固定值**：`GET_PRINTER_COUNT` 返回 1，`GET_PRINTER_NAME` 返回「虚拟打印」，`GET_PAGESIZES_LIST` 返回 `'A4|A5'`，`GET_VALUE` 返回空串，`BASE64_ENCODE` 返回空串。
- **空操作，直接返回 true**：`SET_PRINTER_INDEX(A)`、`SELECT_PRINTER`、`SET_PRINT_MODE`、`SET_SHOW_MODE`、`SET_LICENSES`、`SET_SAVE_MODE`、`WRITE_FILE`、`SEND_PRINT_RAWDATA`。

### 5.7 `HomeScreen`（[HomeScreen.kt](source/app/src/main/java/com/dreamorigin/virtualprint/ui/HomeScreen.kt)）

| 成员 | 行 | 说明 |
| --- | --- | --- |
| `HomeScreen()` | 69 | 顶层界面。在 `ON_RESUME` 时刷新任务列表、悬浮窗权限、电池白名单状态；横屏且宽度 ≥600dp 时改为左右双栏 |
| `taskItems()` | 260 | 「最近任务」区块：列表项、空提示 |
| `StepsCard()` | 280 | 五步使用说明 |
| `WifiPrinterCard()` | 313 | 「本机虚拟打印机（WiFi）」开关，绑定 `IppPrinterState.running` |
| `LodopCard()` | 346 | 「网页打印（LODOP）」开关 + 自动弹出 / 后台保活状态 + 「打开自检页」 |
| `OverlayCard()` | 435 | 悬浮窗权限开关 |
| `PrintSettingsCard()` | 468 | 跳转系统打印设置 |
| `TaskRow()` | 513 | 单条任务：名称、时间、大小，「预览」「删除」按钮 |
| `isBatteryUnrestricted()` | 551 | 查询是否已加入电池优化白名单 |
| `requestBackgroundWhitelist()` | 556 | 先请求电池白名单；已在白名单时引导到 MIUI「省电策略」页 |
| `requestAutoPopupPermission()` | 588 | 有悬浮窗权限时再打开 MIUI 的应用权限编辑页（对应「后台弹出界面」） |
| `openLodopSelfTest()` | 601 | 用浏览器打开 `http://localhost:8000/` |
| `requestOverlayPermission()` | 606 | 打开悬浮窗权限设置页，失败则退回系统设置 |
| `openPrintSettings()` | 617 | 依次尝试三种方式打开系统打印设置 |

### 5.8 `PreviewActivity`（[PreviewActivity.kt](source/app/src/main/java/com/dreamorigin/virtualprint/ui/PreviewActivity.kt)）

| 成员 | 行 | 说明 |
| --- | --- | --- |
| `intent()` | 82 | 伴生对象工厂方法，携带文件路径与显示名两个 extra |
| `PreviewScreen()` | 117 | 顶栏显示名称与页数；底栏为「PDF / 图片」格式切换与保存按钮；`busy` 状态防止重复点击 |
| `PageIndexItem()` | 341 | 横屏模式左侧的页索引卡片 |
| `PageFit()` | 367 | 横屏模式单页大图，宽度取屏宽的 60%，最大 1600 px |
| `PagePreview()` | 397 | 竖屏模式的逐页卡片 |

### 5.9 `LodopPreviewActivity`（[LodopPreviewActivity.kt](source/app/src/main/java/com/dreamorigin/virtualprint/ui/LodopPreviewActivity.kt)）

| 成员 | 行 | 说明 |
| --- | --- | --- |
| `onCreate()` | 82 | 先收起悬浮条，再用 `LodopJobStore.load()` 读取任务；读不到直接关闭 |
| `ensurePdf()` | 112 | 懒加载：首次需要时调用 `LodopPdf.render()` 生成 `cache/lodop/render_*.pdf`，之后复用 |
| `runTask()` | 124 | 统一执行保存 / 打印任务，并更新进度条与 Snackbar |
| `LodopPageCard()` | 275 | 每页一个 `WebView`，宽高比按页面毫米尺寸设置 |

### 5.10 `ShareReceiverActivity`（[ShareReceiverActivity.kt](source/app/src/main/java/com/dreamorigin/virtualprint/ui/ShareReceiverActivity.kt)）

| 成员 | 行 | 说明 |
| --- | --- | --- |
| `onCreate()` | 27 | 校验 `ACTION_SEND` 与 `EXTRA_STREAM`，在子线程调用 `prepare()` |
| `prepare()` | 61 | PDF 直接复制并校验文件头；图片先解码再写入 PDF。输出到 `cache/shared/share_<时间戳>.pdf` |
| `decodeBitmap()` | 88 | 长边超过 3000 px 时按 2 的倍数降采样 |
| `writePdf()` | 105 | 把图片等比居中绘制到 595×842 pt（A4）的单页 PDF |

### 5.11 `util/` 工具函数

| 类 · 函数 | 行 | 说明 |
| --- | --- | --- |
| `PdfRender.pageCount(file)` | [11](source/app/src/main/java/com/dreamorigin/virtualprint/util/PdfRender.kt#L11) | 返回页数，无法打开时返回 0 |
| `PdfRender.renderPage(file, index, targetWidth)` | [30](source/app/src/main/java/com/dreamorigin/virtualprint/util/PdfRender.kt#L30) | 按目标宽度等比渲染一页，失败返回 `null` |
| `LodopPdf.render(activity, job, outFile, onProgress)` | [36](source/app/src/main/java/com/dreamorigin/virtualprint/util/LodopPdf.kt#L36) | 逐页截图并写入多页 PDF；页面尺寸按毫米换算为 pt |
| `LodopPdf.capturePage()` | [74](source/app/src/main/java/com/dreamorigin/virtualprint/util/LodopPdf.kt#L74) | 创建透明且移出屏幕的 `WebView`，尺寸为「毫米 × 96/25.4 × 屏幕密度」像素；JavaScript 关闭 |
| `LodopPdf.loadAndWait()` | [116](source/app/src/main/java/com/dreamorigin/virtualprint/util/LodopPdf.kt#L116) | 挂起直到 `onPageFinished` 后 300 ms，或 15 秒超时 |
| `PdfPrint.print(context, file, jobName)` | [17](source/app/src/main/java/com/dreamorigin/virtualprint/util/PdfPrint.kt#L17) | 用 `PrintDocumentAdapter` 把整个 PDF 原样交给 `PrintManager.print()` |
| `FileSaver.suggestedPdfName()` | [20](source/app/src/main/java/com/dreamorigin/virtualprint/util/FileSaver.kt#L20) | 文件名 = 清理后的名称 + 时间戳 + `.pdf` |
| `FileSaver.writePdfToUri()` | [25](source/app/src/main/java/com/dreamorigin/virtualprint/util/FileSaver.kt#L25) | 复制 PDF 到用户选择的 `Uri` |
| `FileSaver.writeImagesToTree()` | [32](source/app/src/main/java/com/dreamorigin/virtualprint/util/FileSaver.kt#L32) | 每页渲染为宽 1654 px 的 PNG，写入用户选择的文件夹；返回保存数量 |
| `Notifier.notifyReady()` | [50](source/app/src/main/java/com/dreamorigin/virtualprint/util/Notifier.kt#L50) | 「打印内容已就绪」，点击打开 `PreviewActivity` |
| `Notifier.notifyLodopReady()` | [73](source/app/src/main/java/com/dreamorigin/virtualprint/util/Notifier.kt#L73) | 「网页打印内容已就绪」，高优先级渠道，固定通知 ID |
| `Notifier.notifySaved()` | [98](source/app/src/main/java/com/dreamorigin/virtualprint/util/Notifier.kt#L98) | 「已保存」，有 `Uri` 时点击用其他应用打开 |
| `PrintLog.append()` | [15](source/app/src/main/java/com/dreamorigin/virtualprint/util/PrintLog.kt#L15) | 追加一行到 `cache/print.log`，超过 256 KB 清空重写 |

---

## 6. 数据模型与存储

### 6.1 模型

```kotlin
// data/PrintTaskStore.kt
data class PrintTask(
    val filePath: String,   // PDF 在 cache 中的绝对路径
    val name: String,       // 显示名称（打印任务标签、job-name 或分享文件名）
    val createdAt: Long,     // 毫秒时间戳
    val sizeBytes: Long
)

// data/LodopJob.kt
data class LodopPage(val widthMm: Float, val heightMm: Float, val html: String)
data class LodopJob(val name: String, val createdAt: Long, val pages: List<LodopPage>, val file: File)
```

### 6.2 存储位置

| 内容 | 位置 | 保留策略 |
| --- | --- | --- |
| PDF 任务记录 | SharedPreferences `print_tasks`，键 `tasks`，值为 JSON 数组（字段 `path/name/time/size`） | 最多 30 条，超出时删除最旧的记录和文件；文件已不存在则读取时自动跳过 |
| PDF 任务文件 | `cache/jobs/`、`cache/shared/` | 随任务记录清理 |
| LODOP 任务 | `cache/lodop/job_<时间戳>.json` | 最多 20 个 |
| LODOP 生成的 PDF | `cache/lodop/render_<时间戳>.pdf` | 未清理 |
| 指令日志 | `cache/lodop_calls.log` | 超过 512 KB 清空 |
| 运行日志 | `cache/print.log` | 超过 256 KB 清空 |
| 通道开关 | SharedPreferences `ipp_printer`、`lodop_bridge` 的 `enabled` 键 | 默认均为 `true` |

LODOP 任务 JSON 的结构（由 `lodop_shim.js` 的 `capture()` 生成）：

```json
{
  "name": "任务名",
  "created": 1700000000000,
  "pages": [{ "w": 210, "h": 297, "html": "<!DOCTYPE html>…" }],
  "reason": "preview | print | design",
  "calls": [{ "t": 1700000000000, "kind": "init", "name": "…" }]
}
```

---

## 7. 依赖关系

### 7.1 内部依赖

```mermaid
flowchart TD
    MainActivity --> HomeScreen
    HomeScreen --> PrintTaskStore
    HomeScreen --> IppPrinterService
    HomeScreen --> LodopBridgeService
    HomeScreen --> PreviewActivity

    VirtualPrintService --> PrintKeepAliveService
    VirtualPrintService --> PrintTaskStore
    VirtualPrintService --> PreviewActivity
    VirtualPrintService --> Notifier
    VirtualPrintService --> PrintLog

    IppPrinterService --> PrintTaskStore
    IppPrinterService --> PreviewActivity
    IppPrinterService --> Notifier
    IppPrinterService --> PrintLog

    LodopBridgeService --> LodopJobStore
    LodopBridgeService --> LodopPreviewActivity
    LodopBridgeService --> Notifier
    LodopBridgeService --> PrintLog
    lodop_shim.js -.HTTP.-> LodopBridgeService

    ShareReceiverActivity --> PrintTaskStore
    ShareReceiverActivity --> PreviewActivity
    ShareReceiverActivity --> PrintLog

    PreviewActivity --> PdfRender
    PreviewActivity --> FileSaver
    PreviewActivity --> Notifier

    LodopPreviewActivity --> LodopJobStore
    LodopPreviewActivity --> LodopPdf
    LodopPreviewActivity --> FileSaver
    LodopPreviewActivity --> PdfPrint
    LodopPreviewActivity --> Notifier
    LodopPdf --> LodopJob

    Notifier --> PreviewActivity
    Notifier --> LodopPreviewActivity
    PdfPrint --> PdfRender
```

说明：

- `lodop_shim.js` 中页面 `@font-face` 引用 `http://localhost:8000/fonts/SIMSUN.woff2` 与 `STXIHEI.woff2`，由 `LodopBridgeService` 的 `/fonts/` 路由提供。
- 所有 Service 与 Activity 都依赖 `R`、`VirtualPrintTheme`（Compose 界面）等资源。

### 7.2 外部依赖（[app/build.gradle.kts](source/app/build.gradle.kts)）

| 依赖 | 版本 | 用途 |
| --- | --- | --- |
| `androidx.compose:compose-bom` | 2024.06.00 | 统一 Compose 版本 |
| `androidx.compose.ui:ui`、`ui-graphics` | 随 BOM | Compose 运行时与图形（`asImageBitmap`） |
| `androidx.compose.material3:material3` | 随 BOM | Material 3 组件 |
| `androidx.compose.material:material-icons-core` | 随 BOM | 图标（返回、删除） |
| `androidx.activity:activity-compose` | 1.9.0 | `ComponentActivity.setContent`、`rememberLauncherForActivityResult` |
| `androidx.core:core-ktx` | 1.13.1 | `NotificationCompat`、`ContextCompat` |
| `androidx.documentfile:documentfile` | 1.0.1 | `DocumentFile.fromTreeUri`，用于向文件夹写 PNG |
| `androidx.lifecycle:lifecycle-runtime-compose` | 2.8.0 | `LocalLifecycleOwner` |

没有第三方库、没有网络框架、没有 JSON 库（使用系统自带的 `org.json`），也没有测试代码。

### 7.3 构建配置要点

| 文件 | 要点 |
| --- | --- |
| [build.gradle.kts（根）](source/build.gradle.kts) | AGP 8.5.2、Kotlin 插件 1.9.24 |
| [settings.gradle.kts](source/settings.gradle.kts) | 只含 `:app`；`FAIL_ON_PROJECT_REPOS`；仓库优先走阿里云镜像 |
| [app/build.gradle.kts](source/app/build.gradle.kts) | Compose 编译器扩展 1.5.14；Java / JVM target 17；release 未开启混淆 |
| [gradle.properties](source/gradle.properties) | `android.overridePathCheck=true`；`android.nonTransitiveRClass=true`（未指定 JDK 路径） |
| [gradle-wrapper.properties](source/gradle/wrapper/gradle-wrapper.properties) | Gradle 8.7 |

---

## 8. 权限与系统入口

### 8.1 权限（[AndroidManifest.xml](source/app/src/main/AndroidManifest.xml)）

| 权限 | 用途 |
| --- | --- |
| `SYSTEM_ALERT_WINDOW` | 打印完成后直接弹出预览；LODOP 悬浮提示条 |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | 申请电池优化白名单，避免服务被冻结 |
| `POST_NOTIFICATIONS` | Android 13+ 发送通知 |
| `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_DATA_SYNC` | 三个前台服务（类型均为 `dataSync`） |
| `WRITE_EXTERNAL_STORAGE`（`maxSdkVersion=28`） | Android 9 及以下保存到公共目录 |
| `INTERNET`、`ACCESS_NETWORK_STATE`、`ACCESS_WIFI_STATE`、`CHANGE_WIFI_MULTICAST_STATE` | IPP 服务监听局域网与 mDNS |

应用级设置：`usesCleartextTraffic=true`（允许 HTTP 明文）。

### 8.2 组件声明

| 组件 | 导出 | 入口 |
| --- | --- | --- |
| `MainActivity` | 是 | 桌面启动器 |
| `PreviewActivity` | 否 | 仅应用内跳转 |
| `LodopPreviewActivity` | 否 | 仅应用内跳转 |
| `ShareReceiverActivity` | 是 | `ACTION_SEND`，MIME 为 `application/pdf` 或 `image/*`；从最近任务中排除 |
| `VirtualPrintService` | 是 | `android.printservice.PrintService`，受 `BIND_PRINT_SERVICE` 保护；由 `res/xml/print_service.xml` 声明（vendor `DreamOrigin`） |
| `PrintKeepAliveService` | 否 | 仅应用内启动 |
| `IppPrinterService` | 否 | 仅应用内启动 |
| `LodopBridgeService` | 否 | 仅应用内启动 |

---

## 9. 运行方式

### 9.1 前置条件

- JDK 17。`gradle.properties` 不再指定 JDK 路径：用 Android Studio 构建时使用其自带 JDK；命令行构建使用本机 `JAVA_HOME`，需要指向 JDK 17。
- Android SDK，包含 API 34 的平台和 Build Tools。
- 仓库中**没有** `local.properties`。用 Android Studio 打开工程会自动生成；命令行构建需要手动在 `source/` 下创建：

```properties
sdk.dir=D\:\\Android\\Sdk
```

### 9.2 用 Android Studio

1. 选择「Open」，打开 `source` 目录（不是仓库根目录）。
2. 等待 Gradle 同步完成。
3. 连接设备（已开启 USB 调试），选择 `app` 运行配置，点击运行。

### 9.3 用命令行

在 `source` 目录下执行：

```powershell
# 调试包：输出到 source\app\build\outputs\apk\debug\app-debug.apk
.\gradlew.bat assembleDebug

# 构建并安装到已连接的设备
.\gradlew.bat installDebug
```

首次构建需要下载 Gradle 8.7 和全部依赖。

release 包说明：`build.gradle.kts` 没有配置 `signingConfig`，且未开启混淆，`assembleRelease` 产出的是未签名包，不能直接安装，需要另行签名。

### 9.4 安装后的使用步骤

1. 打开应用，授予通知权限。
2. 在系统「设置 → 连接与共享 → 打印」中启用「虚拟打印服务」（首页有跳转按钮）。
3. 按需授予「显示在其他应用上层」和电池优化白名单，以启用自动弹出预览和后台保活。
4. 在任意 App 中选择打印，打印机选「虚拟打印（保存为文件）」或「DSG Virtual Printer」。
5. 在弹出的预览中选择保存为 PDF 或图片。

LODOP 通道自检：在设备浏览器中打开 `http://localhost:8000/`，点击「测试打印」。

---

## 10. 日志与排错

| 现象 | 排查方向 |
| --- | --- |
| 打印后一直显示「正在打印」 | 查看 `cache/print.log` 中 `onPrintJobQueued`、`start()`、`complete()` 的返回值；检查保活服务是否被系统冻结 |
| 打印机列表里没有「DSG Virtual Printer」 | 查看 `print.log` 中 `mDNS 已注册` 或 `mDNS 注册失败 code=…`；确认手机与打印发起端在同一局域网 |
| 网页提示「本机未安装 Lodop 控件」 | 在浏览器打开 `http://localhost:8000/` 确认服务在运行；检查 8000 端口是否被占用（首页会显示「启动失败」） |
| 点了打印没有弹预览 | 检查悬浮窗权限；没有权限时只能通过通知栏打开 |
| 想知道网页调用了哪些 LODOP 指令 | 打开 `http://localhost:8000/lodop/log`，或查看 `cache/lodop_calls.log` |
| 应用闪退 | 用 `adb logcat > log.txt` 抓取日志后排查 |

---

## 11. 已知问题与注意事项

以下是阅读源码时发现的事实，供维护时参考。

### 11.1 版本号

版本号以 `app/build.gradle.kts` 的 `versionName`（`2.9.3`）为准，首页显示的 `app_version`（`v2.9.3 · 网页打印`）已与之对齐。

仍存在的一点：

- `lodop_shim.js` 的 `window.__VIRTUAL_LODOP__` 值为 `'2.9'`，没有小版本位。

### 11.2 环境相关

- `gradle.properties` 不再指定 JDK 路径，构建使用 Android Studio 自带的 JDK 或本机 `JAVA_HOME`，需要是 JDK 17。
- `android.overridePathCheck=true` 用于跳过 AGP 的非 ASCII 路径检查；当前路径是纯英文，该项暂不触发。

### 11.3 未使用的代码

- `printerAttributesGroup()` 只用关键字形式声明纸张，没有输出 `media-col-database` / `media-col-ready` 等集合属性。
- `LodopJobStore.calls()` 没有调用方，任务 JSON 中的 `calls` 字段目前只写入不读取。

### 11.4 行为上的限制

- **IPP 通道**：`deliverDocument()` 只识别 PDF、URF、JPEG、PNG，其余内容以 `.bin` 保存；URF / JPEG / PNG 也只保存不预览。
- **IPP 响应**：无论成功与否，HTTP 状态码固定为 `200 OK`，IPP 状态码固定为 `0x0000`；`Get-Job-Attributes` 忽略客户端传入的 `job-id` 是否存在，统一回复已完成。
- **LODOP 渲染**：`LodopPdf.capturePage()` 关闭了 JavaScript 且页面不可见，`ADD_PRINT_URL` 生成的 `<iframe>` 内容在导出 PDF 时可能无法呈现；预览用的 `LodopPageCard` 则开启了 JavaScript。
- **LODOP 条码**：只有 Code 39 被真正绘制，其他条码类型显示为虚线占位框。
- **LODOP 任务容量**：`cache/lodop/` 只保留最近 20 个任务；更早的任务对应的通知点击后会因文件不存在而直接关闭预览页。
- **首页开关状态**：`WifiPrinterCard` 的开关绑定的是 `IppPrinterState.running`（服务是否真的在监听），而不是 `isEnabled()` 读取的持久化开关，两者在服务启动失败时不一致。
- **保活服务**：`PrintKeepAliveService` 只在任务处理完成后主动停止；如果系统连接了打印服务但用户最终取消打印，服务会在 120 秒超时后自行结束。
- **分享入口**：图片分享统一转成单页 A4 PDF，不会保留原始图片文件。
- **打印回环**：在 `LodopPreviewActivity` 点击「打印」会打开系统打印对话框；如果用户选择的仍是本机的虚拟打印机或 `DSG Virtual Printer`，内容会再次被接收并生成一个新的任务，出现在「最近任务」里。
