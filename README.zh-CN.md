# VlxWebView

[English](README.md) | **简体中文**

[![License](https://img.shields.io/badge/License-Apache--2.0-blue?style=flat-square)](LICENSE)
[![Java](https://img.shields.io/badge/Java-17%2B-orange?style=flat-square)](java/pom.xml)
[![CEF](https://img.shields.io/badge/CEF-151.3.24-green?style=flat-square)](native/host/cef-build/cef-lock.json)

<p>
  <a href="https://github.com/vlinx-io/VelaTerm">
    <picture>
      <source media="(prefers-color-scheme: dark)" srcset="https://raw.githubusercontent.com/vlinx-io/VelaTerm/main/docs/assets/badges/built-with-velaterm-dark.svg">
      <source media="(prefers-color-scheme: light)" srcset="https://raw.githubusercontent.com/vlinx-io/VelaTerm/main/docs/assets/badges/built-with-velaterm-light.svg">
      <img alt="Built with VelaTerm" src="https://raw.githubusercontent.com/vlinx-io/VelaTerm/main/docs/assets/badges/built-with-velaterm-dark.svg" width="196" height="44">
    </picture>
  </a>
</p>

**VlxWebView** 是一个面向 Java 桌面应用的开源 Chromium 内嵌库，目标是以全面的 API 与能力对等成为 **JxBrowser 的开源平替**。Chromium 运行在独立的原生宿主进程（`vlxhost`）中，Java 侧为 100% 纯 Java 客户端，双方通过 Unix Domain Socket 与共享内存通信。

> **本项目使用 [VelaTerm](https://github.com/vlinx-io/VelaTerm) 构建（This project is built with [VelaTerm](https://github.com/vlinx-io/VelaTerm)）。**

完整的源码编译步骤、API 使用示例、平台打包、代码签名与排障指南，请阅读 **[用户与操作手册](docs/user-guide.zh-CN.md)**（英文版见 [User & Operations Manual](docs/user-guide.md)）。

## 核心架构

* **基于 CEF。** 使用 Chromium Embedded Framework（CEF）嵌入层与定向 Chromium/CEF 补丁。使用官方预编译 CEF 包即可编译基础宿主；自动填充存储、拼写检查、Chrome 扩展、文件夹上传与 macOS 离屏 `<select>` 下拉框等增强能力由 `native/host/cef-build/` 下的补丁 CEF 构建提供。

* **进程外隔离。** Java 核心模块不含一行 JNI 或原生代码，不受 JDK 24+ 收紧 JNI 限制的影响。网页或原生进程崩溃时 JVM 保持稳定运行，Chromium 内存完全不占用 JVM 堆空间。

* **Java 17 基线。** 采用 record、sealed interface 等现代 Java 17 特性，并由 `maven-enforcer-plugin` 强制保证 `vlx-webview-core` **零第三方依赖**。

* **离屏渲染优先（`OFF_SCREEN`）。** 一套共享内存取帧管线统一服务四套桌面 UI 工具包——Swing、JavaFX、SWT 与 Compose Desktop，并分别提供各工具包的输入转发、默认对话框/右键菜单集成与生命周期管理。

* **窗口 / 硬件加速模式（`HARDWARE_ACCELERATED`）。** 已支持 SWT 组件（`BrowserView` / `BrowserCanvas`）：
  * Windows 与 Linux（X11）：将 Chromium 原生浏览器窗口直接嵌入为界面控件子窗口；
  * macOS：浏览器保持离屏渲染，将 GPU 纹理经 `IOSurface` Mach port 零拷贝交给界面 `NSView` 下的原生 `CALayer` 合成显示，输入事件由 Java 侧转发（协议详见 [docs/control-protocol.md](docs/control-protocol.md) 的 `0x004C` `WINDOW_ATTACH`）。

* **默认开启 Chromium 沙箱。** Windows 通过官方 CEF bootstrap（`vlxhost.exe` 加载 `vlxhost.dll`）运行，Linux 采用普通用户 user/PID/network namespaces 与 `seccomp`，macOS 采用 CEF Seatbelt 沙箱。可通过 `EngineOptions.newBuilder(...).disableSandbox()` 显式关闭；开启状态下若环境不支持沙箱，启动会明确报错失败，不会静默降级。

## 主要能力

* **引擎、多资料与导航：** 单宿主多浏览器引擎、磁盘持久化与无痕多资料隔离、崩溃隔离与恢复、同步/异步导航与历史管理、HiDPI 与按域名/实例缩放持久化、页内查找。

* **JavaScript 互调与 DevTools：** 双向 JS-Java 互操作（`@JsAccessible` 代理对象、同步 JS 调 Java 的 `JsFunctionCallback`、`JsObject` 句柄、`JsPromise` 链、`JsMap`/`JsSet`/`JsArrayBuffer`）、Chrome DevTools 协议直通（`devToolsCall`）与远程调试。

* **跨进程 DOM 与事件：** 通过 `browser.mainFrame().flatMap(Frame::document)` 访问完整的 DOM 查询、修改、XPath、元素几何、文件框赋值、`EditorCommand` 编辑命令与 DOM 事件监听。

* **网络与安全：** 自定义 URL 协议与流式 `UrlRequestJob`、请求与上传体拦截改写、响应字节观察、Cookie 访问过滤、代理配置（`Custom`、`Url`/PAC、`Direct`、`System`、`AutoDetect`）、HTTP 认证与认证缓存、TLS 证书错误回调。

* **页面交互、媒体与捕获：** 离屏弹出层（`<select>`、日期选择器）、鼠标指针同步、自定义右键菜单、真实弹窗、JS/文件/颜色/外部协议对话框、页内拖放、PDF 打印与内置 PDF 查看器开关、解包 Chrome 扩展、拼写检查、自动填充存储、音频控制、Cast 投屏路由与屏幕/窗口捕获。

## 快速上手

> Windows / Linux 编译说明、补丁 CEF 构建、平台原生二进制 JAR 打包与全量 API 配方详见 **[用户与操作手册](docs/user-guide.zh-CN.md)**。

### 1. 编译原生宿主（`vlxhost`）

```bash
cd native/host
./fetch_cef.sh
mkdir -p build && cd build
cmake -G Ninja -DPROJECT_ARCH=arm64 -DCMAKE_BUILD_TYPE=Release ..
ninja vlxhost
```

按目标平台调整 `-DPROJECT_ARCH`（例如 `arm64`、`x86_64` 或 `x86`）。

### 2. 编译并本地安装 Java 模块

```bash
cd java && mvn install -DskipTests
```

### 3. 在 Java 应用中嵌入（Swing 示例）

在项目的 `pom.xml` 中引入对应 UI 模块（`vlx-webview-swing` / `-javafx` / `-swt` / `-compose`）：

```xml
<dependency>
  <groupId>io.vlinx.webview</groupId>
  <artifactId>vlx-webview-swing</artifactId>
  <version>0.1.1-SNAPSHOT</version>
</dependency>
```

最小示例：

```java
Engine engine = Engine.newInstance(
        EngineOptions.newBuilder(RenderingMode.OFF_SCREEN)
                .userDataDir(Path.of(System.getProperty("user.home"), ".my-app", "profile"))
                .build());
Browser browser = engine.newBrowser();

SwingUtilities.invokeLater(() -> {
    JFrame frame = new JFrame("VlxWebView");
    frame.add(BrowserView.newInstance(browser), BorderLayout.CENTER);
    frame.setSize(1200, 800);
    frame.setVisible(true);
    browser.navigation().loadUrl("https://example.com");
});
```

启动时通过 `-Dvlxwebview.host=/path/to/vlxhost` 指定宿主路径（或在 classpath 中引入打包好的平台二进制 JAR 自动解压）。Swing、JavaFX、SWT、JFace 与 Compose Desktop 的完整可运行示例工程均位于 [samples/](samples/) 目录。

## 仓库结构

| 目录 | 说明 |
| --- | --- |
| `java/vlx-webview-core` | 核心客户端：控制面协议、共享内存取帧、引擎/资料/浏览器生命周期、DOM、网络与 JS 互调（**零第三方依赖**） |
| `java/vlx-webview-swing` | Swing 界面组件 `BrowserView` / `BrowserPanel`（零第三方依赖） |
| `java/vlx-webview-javafx` | JavaFX 界面组件 `BrowserView`（基于 `PixelBuffer` 的零拷贝取帧路径） |
| `java/vlx-webview-swt` | SWT 界面组件 `BrowserView` / `BrowserCanvas`（支持 `OFF_SCREEN` 与 `HARDWARE_ACCELERATED` 窗口模式） |
| `java/vlx-webview-compose` | Compose Desktop 界面组件 `BrowserView`（Kotlin） |
| `native/host/` | C++/Objective-C++ 原生宿主 `vlxhost`、CMake 构建配置、`package_native.py` 与 `cef-build/` 补丁构建体系 |
| `samples/` | 五套独立 Maven 浏览器示例（Swing、JavaFX、SWT、JFace、Compose Desktop） |
| `docs/` | 操作手册、二进制控制面协议、共享内存布局与测试说明 |
| `tools/` | 三平台统一回归脚本（`regress.py`）、手工测试启动器、集成验收套件与质量探针 |

## UI 工具包对比

| 模块 | 组件类 | 支持渲染模式 | 离屏 Java 侧像素拷贝次数 | 每帧图像分配 |
| --- | --- | --- | --- | --- |
| `vlx-webview-swing` | `swing.BrowserView` / `BrowserPanel` | `OFF_SCREEN` | 1 | 复用缓冲 |
| `vlx-webview-javafx` | `javafx.BrowserView` | `OFF_SCREEN` | **0**（`PixelBuffer` 直接视图） | 复用缓冲 |
| `vlx-webview-swt` | `swt.BrowserView` / `BrowserCanvas` | `OFF_SCREEN`、`HARDWARE_ACCELERATED` | 2（macOS 支持 `CocoaSurface` 原地写入） | macOS 复用 |
| `vlx-webview-compose` | `compose.BrowserView` | `OFF_SCREEN` | 2 | 每帧位图 |

## 文档导航

* **[用户与操作手册（简体中文）](docs/user-guide.zh-CN.md)** / **[User & Operations Manual (English)](docs/user-guide.md)** —— 从零编译、宿主发现、运行配置、四套 UI 嵌入、核心 API 配方、打包签名与排障
* **[控制面协议](docs/control-protocol.md)** —— Java 与原生宿主之间的二进制控制面协议规范
* **[共享内存布局](docs/shared-memory-layout.md)** —— 共享内存帧缓冲结构与无锁同步机制
* **[GPU 共享纹理与四套 UI 管线](docs/gpu-shared-texture-and-ui-toolkits.md)** —— Swing / JavaFX / SWT / Compose 渲染管线详述
* **[测试指南](docs/testing.md)** —— 自动化回归套件、沙箱验证与手工测试方法
* **[原生宿主构建说明](native/host/README.md)** 与 **[补丁 CEF 构建说明](native/host/cef-build/README.md)** —— 原生编译与自建补丁 CEF 工作流
* **[示例工程说明](samples/README.md)** —— 五套独立 Maven 示例的使用方式

## 开源许可

本项目基于 [Apache License, Version 2.0](LICENSE) 许可协议开源。
