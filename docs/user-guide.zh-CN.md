# VlxWebView 用户与操作手册

[English](user-guide.md) | **简体中文**

本手册涵盖 **VlxWebView** 的源码编译、原生 Chromium 宿主（`vlxhost`）配置与运行、Swing / JavaFX / SWT / Compose Desktop 四套桌面 UI 集成、核心浏览器 API 使用配方、分发打包与 macOS 代码签名、自动化测试运行以及常见故障排查。

> **本项目使用 [VelaTerm](https://github.com/vlinx-io/VelaTerm) 构建（This project is built with [VelaTerm](https://github.com/vlinx-io/VelaTerm)）。**

---

## 目录

1. [环境要求与支持平台](#1-环境要求与支持平台)
2. [从源码构建](#2-从源码构建)
3. [宿主发现与运行期配置](#3-宿主发现与运行期配置)
4. [Engine、Profile 与生命周期管理](#4-engineprofile-与生命周期管理)
5. [UI 工具包集成与线程模型](#5-ui-工具包集成与线程模型)
6. [导航、页面事件与运行期设置](#6-导航页面事件与运行期设置)
7. [JavaScript 双向互调与跨进程 DOM](#7-javascript-双向互调与跨进程-dom)
8. [网络拦截、Cookie、代理、TLS 与下载](#8-网络拦截cookie代理tls-与下载)
9. [对话框、弹窗、打印 PDF、DevTools、扩展与捕获](#9-对话框弹窗打印-pdfdevtools扩展与捕获)
10. [打包分发、代码签名、回归测试与排障](#10-打包分发代码签名回归测试与排障)

---

## 1. 环境要求与支持平台

### 基础软件要求

| 组件 | 最低要求 | 说明 |
| --- | --- | --- |
| JDK | **Java 17+** | `vlx-webview-core` 按 `--release 17` 编译，零第三方依赖 |
| Maven | **3.9+** | 构建 5 个 Java/Kotlin 模块及独立示例工程 |
| CMake 与 Ninja | CMake 3.21+、Ninja | 仅从源码编译 `vlxhost` 时需要 |
| Python | Python 3.9+ | 用于 `fetch_cef.py`、`package_native.py`、`cef-build/build.py` 与 `tools/regress.py` |
| C++ 工具链 | Xcode（macOS）、VS 2022 MSVC（Windows）、Clang/GCC + GTK3/X11 开发头（Linux） | 仅从源码编译 `vlxhost` 时需要 |

### 平台支持矩阵

| 平台 | 目标架构 | 离屏模式（`OFF_SCREEN`） | 窗口 / 硬件加速模式（SWT `HARDWARE_ACCELERATED`） | Chromium 沙箱机制 |
| --- | --- | --- | --- | --- |
| macOS | `arm64`、`x86_64` | 支持 | 支持（`IOSurface` + Mach port -> `CALayer`） | Seatbelt 沙箱 |
| Windows | `x86_64`、`x86`、`arm64` | 支持 | 支持（原生子窗口 `HWND` 嵌入） | 官方 CEF bootstrap + `chrome_elf.dll` |
| Linux | `x86_64`、`arm64` | 支持 | 支持（X11 `XReparentWindow`；Wayland 下通过 `GDK_BACKEND=x11` 走 XWayland） | 普通用户 user/PID/network namespaces + `seccomp` |

---

## 2. 从源码构建

### 2.1 官方预编译 CEF 与补丁 CEF 的区别

VlxWebView 在 [`native/host/cef-build/cef-lock.json`](../native/host/cef-build/cef-lock.json) 中锁定了 CEF 版本 **`151.3.24+g2384915+chromium-151.0.7922.174`**。

* **官方预编译 CEF（`fetch_cef.sh` / `fetch_cef.py`）**：几分钟即可拉取完成，支持核心网页浏览、DOM、JS 双向互调、网络拦截、自定义协议、PDF 打印、多资料隔离、下载与窗口模式。

* **补丁 CEF（`native/host/cef-build/`）**：在 CEF 与 Chromium 上应用 7 个 CEF 补丁和 4 个 Chromium 补丁，额外解锁以下能力：
  * macOS 离屏 `<select>` 下拉框渲染（`0001-osr-mac-internal-select-popup.patch`）
  * 拼写检查与自定义词典 API（`0003-spellcheck-api.patch`）
  * 自动填充存储与建议 API——地址、信用卡、密码库（`0004`、`0006` 及 Chromium `0001`、`0003`）
  * 扩展管理 API（`0005-extension-manager-api.patch`）
  * 无痕资料纯内存服务（`0007` 及 Chromium `0002`）
  * 离屏模式文件夹上传不再卡死在不可见确认弹窗（Chromium `0004`）

若运行在未打补丁的官方 CEF 宿主上，调用上述补丁专属能力会明确返回错误 `"The current engine does not support this capability"`，不会静默失败或崩溃。

### 2.2 编译原生宿主（`vlxhost`）

#### macOS（`arm64` / `x86_64`）

```bash
cd native/host
./fetch_cef.sh
mkdir -p build && cd build
cmake -G Ninja -DPROJECT_ARCH=arm64 -DCMAKE_BUILD_TYPE=Release ..
ninja vlxhost
```

编译产物位于 `native/host/build/Release/vlxhost.app/Contents/MacOS/vlxhost`（同时包含供 SWT `HARDWARE_ACCELERATED` 模式加载的 `Contents/Frameworks/libvlxwebview-mac.dylib`）。

整理一份可直接分发或指向 `chromiumDir` 的 macOS 宿主目录（含 `vlxhost.app` 及许可证文件）：

```bash
native/host/stage_mac.zsh /path/to/staged-mac-host
```

#### Windows（`x86_64`）

在 **Visual Studio 2022 x64 Native Tools Command Prompt** 中执行：

```cmd
cd native\host
python fetch_cef.py --target windows64
cmake -S . -B build -G Ninja -DPROJECT_ARCH=x86_64 -DUSE_SANDBOX=ON -DCMAKE_BUILD_TYPE=Release
ninja -C build vlxhost
```

产物位于 `native\host\build\Release\`，包含 `vlxhost.exe`（bootstrap）、`vlxhost.dll`、`libcef.dll`、`chrome_elf.dll` 及 CEF 资源文件。复制或打包时必须将整个 `Release` 目录一并带走。

#### Linux（`x86_64` / `arm64`）

```bash
cd native/host
python3 fetch_cef.py --target linux64
cmake -S . -B build -G Ninja -DPROJECT_ARCH=x86_64 -DUSE_SANDBOX=ON -DCMAKE_BUILD_TYPE=Release
ninja -C build vlxhost
```

产物位于 `native/host/build/Release/`，包含 `vlxhost`、`libcef.so` 及 CEF 资源文件。

#### 配置期强制检查补丁 CEF

在 CMake 配置时附加 `-DVLX_REQUIRE_PATCHED_CEF=ON`，若 `native/host/third_party/` 下的 CEF 未包含 VlxWebView 补丁则会立即报错中止。从源码编译补丁 CEF 的完整步骤请参见 [`native/host/cef-build/README.md`](../native/host/cef-build/README.md)（`00-check-env.sh` 至 `04-install.sh` 或 `python3 build.py`）。

### 2.3 编译并本地安装 Java / Kotlin 模块

```bash
cd java
mvn install -DskipTests
```

命令会将 `0.1.1-SNAPSHOT` 安装到本地 `~/.m2/repository`：

* `io.vlinx.webview:vlx-webview-parent`
* `io.vlinx.webview:vlx-webview-core`（由 `maven-enforcer-plugin` 强制校验零第三方依赖）
* `io.vlinx.webview:vlx-webview-swing`
* `io.vlinx.webview:vlx-webview-javafx`
* `io.vlinx.webview:vlx-webview-swt`
* `io.vlinx.webview:vlx-webview-compose`

### 2.4 打包平台原生二进制 JAR

如需像 JxBrowser（`jxbrowser-mac-arm` / `-win64` / `-linux64`）一样通过 classpath JAR 自动分发宿主，运行 `native/host/package_native.py`：

```bash
python3 native/host/package_native.py \
  --build-dir native/host/build \
  --version 0.1.1-SNAPSHOT \
  --out /path/to/native-jars
```

脚本会生成确定性的平台二进制 `.jar`（内含 `io/vlinx/webview/native/<platform>/host.tar.gz` 与带 SHA-256 校验的 `host.properties`）及配套 `.pom`。可通过以下命令安装到本地 Maven 仓库：

```bash
mvn install:install-file \
  -Dfile=/path/to/native-jars/vlx-webview-mac-arm-0.1.1-SNAPSHOT.jar \
  -DpomFile=/path/to/native-jars/vlx-webview-mac-arm-0.1.1-SNAPSHOT.pom
```

---

## 3. 宿主发现与运行期配置

### 宿主查找优先级

调用 `Engine.newInstance(...)` 或 `Browser.launch(...)` 时，VlxWebView 按以下顺序解析 `vlxhost`：

1. **代码显式路径**：`BrowserOptions.builder().hostExecutable(Path)`（独立浏览器启动）。
2. **系统属性或环境变量**：`-Dvlxwebview.host=/path/to/vlxhost` 或 `VLXWEBVIEW_HOST=/path/to/vlxhost`。
3. **引擎 `chromiumDir`**：`EngineOptions.newBuilder(...).chromiumDir(Path.of("/path/to/host-dir"))`。若该目录尚无宿主且 classpath 上存在对应平台的二进制 JAR，会自动解压到该目录。
4. **classpath 自动解压**：未设置宿主路径与 `chromiumDir` 时，自动从 classpath 查找本平台二进制 JAR，在文件锁保护和 SHA-256 校验下解压到 `<系统临时目录>/VlxWebView/<版本>`。

也可以在应用启动时预解压，或接入自定义下载/交付源：

```java
// 预解压到默认目录或指定目录
ChromiumBinaries.deliverToDefaultDirectory();
ChromiumBinaries.deliverTo(Path.of("/opt/myapp/chromium"));

// 自定义交付来源（例如从自有 CDN 按需下载）
ChromiumBinaries.deliverTo(Path.of("/opt/myapp/chromium"), targetDir -> {
    // 将 vlxhost 宿主目录写入 targetDir
});
```

### 运行目录与 Socket 路径长度

控制通道 socket、共享内存帧缓冲与临时缓存默认位于 `~/Temp/vlx-webview`。面向终端用户分发的应用应改为独立的应用缓存目录：

```bash
java -Dvlxwebview.runtimeDir="$HOME/Library/Caches/MyApp/webview" ...
```

Unix Domain Socket 路径在 macOS 上有 104 字节上限（Linux 为 108 字节）。当配置的运行目录路径过长时，VlxWebView 会自动回退到系统临时目录下的短路径，确保正常启动。

### 系统属性与环境变量一览

| 系统属性 | 环境变量 | 作用 |
| --- | --- | --- |
| `vlxwebview.host` | `VLXWEBVIEW_HOST` | 显式指定 `vlxhost` 可执行文件路径 |
| `vlxwebview.runtimeDir` | `VLXWEBVIEW_RUNTIME_DIR` | 指定控制 socket、共享内存帧与临时缓存根目录 |
| `vlxwebview.swt.reuseImage` | -- | 设为 `false` 可关闭 macOS SWT 离屏模式下的 `CocoaSurface` 原地复用 |
| `vlxwebview.sandboxUnsupportedHost` | -- | 供 `SandboxAcceptance` 使用的受限宿主路径 |

---

## 4. Engine、Profile 与生命周期管理

### 创建 Engine

一个 `Engine` 对应一个原生 `vlxhost` 进程，内部可同时承载多个 `Profile` 与多个 `Browser` 实例：

```java
EngineOptions options = EngineOptions.newBuilder(RenderingMode.OFF_SCREEN)
        .userDataDir(Path.of(System.getProperty("user.home"), ".my-app", "chromium-data"))
        .language(Language.ENGLISH_US)
        .userAgent("MyApp/1.0")
        .remoteDebuggingPort(19222)           // 可选远程调试端口（建议使用非默认冷门端口）
        .diskCacheSize(128L * 1024 * 1024)    // 128 MiB 磁盘缓存上限
        .timeZone(ZoneId.of("UTC"))
        .enableAutoplay()
        .addSwitch("--enable-logging=stderr")
        .build();

Engine engine = Engine.newInstance(options);
Browser browser = engine.newBrowser();
```

常用 `EngineOptions.Builder` 配置项：

* `.userDataDir(Path)` —— Cookie、`localStorage`、IndexedDB、缓存、扩展与自动填充数据的持久化目录；不设置时自动建临时目录并在 `engine.close()` 时清理。同一 `userDataDir` 不能同时被两个活跃 `Engine` 占用。
* `.enableIncognito()` —— 以无痕模式启动引擎（不落盘）。
* `.disableSandbox()` —— 显式关闭 Chromium 沙箱（默认开启）。
* `.disableGpu()` —— 关闭硬件 GPU 加速。
* `.disableWebSecurity()` / `.allowFileAccessFromFiles()` —— 放宽特定本地工具场景下的同源限制。
* `.addScheme(Scheme.of("app"), interceptCallback)` —— 注册自定义 URL 协议处理器。
* `.passwordStore(PasswordStore.BASIC)` —— 控制 Linux/macOS 下的系统钥匙串接入方式。

### 多资料（Profile）隔离

单个 `Engine` 进程内可创建多个互相隔离的持久化资料与无痕资料：

```java
Profiles profiles = engine.profiles();
Profile defaultProfile = profiles.defaultProfile();
Profile workProfile = profiles.newProfile("work");            // 持久化独立资料
Profile tempProfile = profiles.newIncognitoProfile("temp");   // 内存无痕资料

Browser workBrowser = workProfile.newBrowser();
Browser tempBrowser = tempProfile.newBrowser();

// 资料级服务即使在尚未创建 Browser 时也可以直接操作
workProfile.cookieStore().set(Cookie.newBuilder("example.com")
        .name("session")
        .value("abc")
        .path("/")
        .build());
workProfile.proxy().config(CustomProxyConfig.newInstance("http=127.0.0.1:18888", "<local>"));

// 删除资料前需先关闭该资料下的所有浏览器
workBrowser.close();
profiles.delete(workProfile);
```

### 引擎事件与安全关闭

```java
engine.on(EngineCrashed.class, event ->
        System.err.println("Host process crashed, exitCode=" + event.exitCode()));
engine.on(EngineClosed.class, event ->
        System.out.println("Engine closed"));

// 退出顺序：先在 UI 线程关闭视图组件，再在后台线程调用 engine.close()
engine.close();
```

---

## 5. UI 工具包集成与线程模型

### 渲染模式选择

* **`RenderingMode.OFF_SCREEN`（离屏模式）**：支持**全部四套 UI 工具包**（Swing、JavaFX、SWT、Compose Desktop）。Chromium 将画面写入共享内存，Java 侧绘制到控件中；支持透明背景、控件叠加，且零 JNI。

* **`RenderingMode.HARDWARE_ACCELERATED`（窗口 / 硬件加速模式）**：目前支持 **SWT** 三平台：
  * Windows 与 Linux（X11）：Chromium 原生子窗口直接嵌入 SWT `BrowserView`，获得原生 GPU 合成体验；Linux Wayland 会话下请以 `GDK_BACKEND=x11` 启动 JVM，使 SWT 与 Chromium 共用 XWayland。
  * macOS：宿主通过 `IOSurface` Mach port 将 GPU 纹理零拷贝交给 `libvlxwebview-mac.dylib` 挂载的 `CALayer`，60 fps 动画场景下 CPU 占用可降低约 60%。

```java
// SWT 窗口 / 硬件加速模式
Engine engine = Engine.newInstance(EngineOptions.newBuilder(RenderingMode.HARDWARE_ACCELERATED).build());
Browser browser = engine.newBrowser();
io.vlinx.webview.swt.BrowserView view = io.vlinx.webview.swt.BrowserView.newInstance(shell, browser);
```

### 各工具包最小嵌入方式

#### Swing（`vlx-webview-swing`）

```java
import io.vlinx.webview.swing.BrowserView;

// 在 AWT EDT 线程创建 BrowserView
SwingUtilities.invokeLater(() -> {
    BrowserView view = BrowserView.newInstance(browser);
    frame.add(view, BorderLayout.CENTER);
    // 窗口关闭时：先 view.close()，再在后台线程执行 engine.close()
});
```

Swing 模块会自动注册默认的 `JOptionPane` / `JFileChooser` / `JPopupMenu` 回调。如需将文件选择器切换为系统原生面板，可参考 `samples/swing-browser/src/main/java/samples/NativeDialogs.java`。

#### JavaFX（`vlx-webview-javafx`）

```java
import io.vlinx.webview.javafx.BrowserView;

// 在 Application.start(Stage stage) 内：
BrowserView view = BrowserView.newInstance(browser);
BorderPane root = new BorderPane(view);
stage.setScene(new Scene(root, 1200, 800));
// 在 Application.stop() 内：view.close(); engine.close();
```

JavaFX 模块通过 `PixelBuffer` 直接映射共享内存（Java 侧零拷贝），默认使用系统原生的 `FileChooser` 与 `DirectoryChooser`。

#### SWT（`vlx-webview-swt`）

```java
import io.vlinx.webview.swt.BrowserView;

Display display = new Display();
Shell shell = new Shell(display);
shell.setLayout(new GridLayout(1, false));
BrowserView view = BrowserView.newInstance(shell, browser);
view.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
// macOS 上启动 JVM 必须附加参数：-XstartOnFirstThread
```

#### Compose Desktop（`vlx-webview-compose`，Kotlin）

```kotlin
import io.vlinx.webview.compose.BrowserView

Window(onCloseRequest = { /* 在后台线程调用 engine.close()，随后 exitApplication() */ }) {
    BrowserView(browser, Modifier.fillMaxSize())
}
```

### 线程使用规范（必读）

* **浏览器事件与回调运行在非 UI 线程上。** 在回调中更新界面必须切回各工具包的 UI 线程（`SwingUtilities.invokeLater`、`Platform.runLater`、`display.asyncExec` 或 `EventQueue.invokeLater`）。
* **不要在 UI 线程直接阻塞等待耗时操作。** 按钮点击等 UI 交互应优先使用带回调的异步重载（如 `frame.executeJavaScript(script, callback)` 或 `*Async()` 方法）。
* **禁止在控制通道读线程或同步事件回调内再次调用阻塞式同步方法。** VlxWebView 会主动检测并立即抛出 `IllegalStateException` 以防止死锁。

---

## 6. 导航、页面事件与运行期设置

### 导航与历史记录

```java
Navigation nav = browser.navigation();

// 异步或阻塞等待加载完成
nav.loadUrl("https://example.com");
nav.loadUrlAndWait("https://example.com", Duration.ofSeconds(15));

// 带表单体与自定义请求头的 POST 导航
LoadUrlParams params = LoadUrlParams.newBuilder("https://example.com/submit")
        .uploadData(FormData.newBuilder()
                .addPair(FormData.Pair.of("user", "alice"))
                .build())
        .addExtraHeader(HttpHeader.of("X-App", "vlx-webview"))
        .build();
nav.loadUrl(params);

// 历史前进、后退、刷新与跳转
if (nav.canGoBack()) nav.goBack();
if (nav.canGoForward()) nav.goForward();
nav.reload();
nav.reloadAndCheckForRepost();
List<NavigationEntry> entries = nav.entries();
nav.goToIndex(0);
```

### 导航拦截与自定义错误页

```java
// 导航开始前决定放行或忽略
browser.set(StartNavigationCallback.class, params ->
        params.url().startsWith("https://")
                ? StartNavigationCallback.Response.start()
                : StartNavigationCallback.Response.ignore());

// 自定义网络错误页
browser.set(ShowNetErrorPageCallback.class, params ->
        ShowNetErrorPageCallback.Response.show(
                "<html><body><h1>Offline</h1><p>" + params.error() + "</p></body></html>"));

// 自定义 HTTP 空响应体 4xx/5xx 错误页
browser.set(ShowHttpErrorPageCallback.class, params ->
        ShowHttpErrorPageCallback.Response.show(
                "<html><body><h1>HTTP " + params.httpStatus().value() + "</h1></body></html>"));
```

### 页面与浏览器事件

```java
Subscription sub = browser.on(TitleChanged.class, e -> System.out.println("Title: " + e.title()));
browser.on(ConsoleMessageReceived.class, e ->
        System.out.println("[" + e.consoleMessage().level() + "] " + e.consoleMessage().message()));
browser.on(RenderProcessTerminated.class, e ->
        System.err.println("Renderer terminated: " + e.status() + " exitCode=" + e.exitCode()));
browser.on(BrowserClosed.class, e -> System.out.println("Browser closed"));

// 不再监听时取消订阅
sub.unsubscribe();
```

### 运行期浏览器设置

```java
BrowserSettings settings = browser.settings();
settings.enableJavaScript();
settings.enableImages();
settings.enableLocalStorage();
settings.enableTransparentBackground();
settings.hideScrollbars();
settings.defaultFontSize(16);
settings.webRtcIpHandlingPolicy(WebRtcIpHandlingPolicy.DISABLE_NON_PROXIED_UDP);
```

---

## 7. JavaScript 双向互调与跨进程 DOM

### Java 执行页面 JavaScript

```java
Frame mainFrame = browser.mainFrame().orElseThrow();

// 同步执行（请在后台线程调用）
String title = mainFrame.executeJavaScript("document.title");

// 异步回调执行（可在 UI 线程安全调用）
mainFrame.<String>executeJavaScript("document.title", result ->
        System.out.println("Title = " + result));
```

### 页面 JavaScript 同步调用 Java（`@JsAccessible` 与 `JsFunctionCallback`）

使用 `@JsAccessible` 标注允许暴露给页面的类或方法并挂载到 `window` 上。页面 JavaScript 调用注入对象时以**同步方式**直接返回结果（与 JxBrowser 一致）：

```java
public final class AppBridge {
    @JsAccessible
    public String greet(String name) {
        return "Hello, " + name;
    }
}

JsObject window = mainFrame.executeJavaScript("window");
window.putProperty("app", new AppBridge());

// 也可以直接通过 JsFunctionCallback 挂载 Lambda 函数
window.putProperty("add", (JsFunctionCallback) args ->
        ((Number) args[0]).doubleValue() + ((Number) args[1]).doubleValue());

// 页面 JS 中可直接同步调用：
//   const msg = window.app.greet("World");  // "Hello, World"
//   const sum = window.add(2, 3);           // 5
```

> **注意：** 当页面正阻塞在某次同步 JS-调-Java 回调中时，请勿在回调线程内同步读取传入的 `JsObject` 属性（否则会立即抛出 `IllegalStateException`）；如需访问页面对象属性，请在回调返回后异步读取。

### JS 集合类型与 Promise

页面里的对象、数组、Map、Set、函数、ArrayBuffer 与 Promise 均映射为实时句柄（`JsObject`、`JsArray`、`JsMap`、`JsSet`、`JsFunction`、`JsArrayBuffer`、`JsPromise`）：

```java
JsPromise promise = mainFrame.executeJavaScript("Promise.resolve(42)");
promise.then(value -> System.out.println("Resolved: " + value));
```

### 跨进程 DOM 操作与事件

```java
Document doc = browser.mainFrame().flatMap(Frame::document).orElseThrow();

// 查询与修改表单控件
doc.findElementById("username").ifPresent(el -> {
    if (el instanceof InputElement input) {
        input.value("alice");
    }
});

// 代码为 <input type="file"> 填充文件
doc.findElementById("upload").ifPresent(el -> {
    if (el instanceof InputElement input) {
        input.file("/path/to/report.pdf");
    }
});

// 注册 DOM 事件监听并在注册时声明 preventDefault
doc.findElementById("submit-btn").ifPresent(btn ->
        btn.addEventListener(EventType.CLICK,
                event -> System.out.println("Clicked!"),
                EventOptions.builder().preventDefault(true).build()));

// 在当前焦点 Frame 上执行 Blink 编辑命令
mainFrame.execute(EditorCommand.selectAll());
```

---

## 8. 网络拦截、Cookie、代理、TLS 与下载

### Cookie、HTTP 缓存与 HTTP 认证

```java
CookieStore cookies = engine.cookieStore();
cookies.set(Cookie.newBuilder("example.com")
        .name("theme")
        .value("dark")
        .path("/")
        .secure()
        .httpOnly()
        .sameSite(Cookie.SameSite.LAX_MODE)
        .build());
cookies.persist();

// 清空 HTTP 缓存与 HTTP 认证凭据缓存
engine.httpCache().clear();
engine.httpAuthCache().clear();

// 响应 HTTP Basic 401/407 认证质询
engine.network().set(AuthenticateCallback.class, (params, tell) ->
        tell.authenticate("username", "password"));
```

### 请求拦截、改写与自定义流式协议

```java
Network network = engine.network();

// 请求发出前取消或重定向
network.set(BeforeUrlRequestCallback.class, params -> {
    if (params.urlRequest().url().contains("tracker.example")) {
        return BeforeUrlRequestCallback.Response.cancel();
    }
    return BeforeUrlRequestCallback.Response.proceed();
});

// 发送前改写请求头
network.set(BeforeStartTransactionCallback.class, params -> {
    List<HttpHeader> headers = new ArrayList<>(params.httpHeaders());
    headers.add(HttpHeader.of("X-Client", "VlxWebView"));
    return BeforeStartTransactionCallback.Response.override(headers);
});

// 监听响应体字节
network.on(ResponseBytesReceived.class, event ->
        System.out.println(event.urlRequest().url() + " -> " + event.data().length + " bytes"));
```

通过 `EngineOptions.Builder.addScheme` 注册支持分块流式输出的自定义协议（无 16 MB 单消息体积限制）：

```java
EngineOptions opts = EngineOptions.newBuilder(RenderingMode.OFF_SCREEN)
        .addScheme(Scheme.of("app"), params -> {
            UrlRequestJob job = params.newUrlRequestJob(
                    UrlRequestJob.Options.newBuilder(HttpStatus.OK)
                            .addHttpHeader(HttpHeader.of("Content-Type", "text/html; charset=utf-8"))
                            .build());
            job.write("<h1>Served from Java</h1>".getBytes(StandardCharsets.UTF_8));
            job.complete();
            return InterceptUrlRequestCallback.Response.intercept(job);
        })
        .build();
```

### 代理配置

```java
Proxy proxy = engine.proxy();
proxy.config(CustomProxyConfig.newInstance("http=127.0.0.1:18888;https=127.0.0.1:18888", "<local>"));
proxy.config(UrlProxyConfig.newInstance("http://127.0.0.1:18889/proxy.pac"));
proxy.config(DirectProxyConfig.newInstance());
proxy.config(SystemProxyConfig.newInstance());
proxy.config(AutoDetectProxyConfig.newInstance());
```

### TLS 证书错误回调与下载控制

```java
// 遇到证书错误时选择放行、显示错误页或取消导航
engine.network().set(CertificateErrorCallback.class, (params, tell) -> {
    if (params.url().startsWith("https://localhost")) {
        tell.allow();
    } else {
        tell.deny();
    }
});

// 接管文件下载并监听进度与完成事件
browser.set(StartDownloadCallback.class, (params, tell) -> {
    Path dest = Path.of("/tmp", params.download().target().suggestedFileName());
    params.download().on(DownloadUpdated.class, u ->
            System.out.println("Downloaded " + u.receivedBytes() + " bytes"));
    params.download().on(DownloadFinished.class, f ->
            System.out.println("Saved to " + dest));
    tell.download(dest);
});
```

---

## 9. 对话框、弹窗、打印 PDF、DevTools、扩展与捕获

### 对话框、文件选择、颜色选择器与外部协议

所有页面回调统一通过 `browser.set(XxxCallback.class, ...)` 注册（各 UI 模块自带默认处理，显式注册的回调优先级更高）：

* **JS 对话框**：`AlertCallback`、`ConfirmCallback`、`PromptCallback`、`BeforeUnloadCallback`、`BeforeFormRepostCallback`
* **文件与文件夹选择**：`OpenFileCallback`、`OpenFilesCallback`、`OpenFolderCallback`、`SaveFileCallback`
* **颜色选择器**：`SelectColorCallback`
* **外部协议唤起**：`OpenExternalAppCallback`
* **右键菜单**：`ShowContextMenuCallback`
* **CSS 注入**：`InjectCssCallback`（在文档开始阶段以低优先级级联层注入可构造样式表）

### 弹窗窗口（`window.open`）

```java
browser.set(CreatePopupCallback.class, params ->
        CreatePopupCallback.Response.create());

browser.set(OpenPopupCallback.class, params -> {
    Browser popup = params.popupBrowser();
    // 可按 params.initialBounds() 尺寸将 popup 嵌入新窗口
    return OpenPopupCallback.Response.proceed();
});
```

### 打印为 PDF 与内置 PDF 查看器开关

```java
// 响应 window.print() 或 browser.mainFrame().ifPresent(Frame::print)
browser.set(PrintCallback.class, (params, tell) -> tell.print());
browser.set(PrintHtmlCallback.class, (params, tell) -> {
    PdfPrinter<PdfPrinter.HtmlSettings> pdf = params.printers().pdfPrinter();
    PrintJob<PdfPrinter.HtmlSettings> job = pdf.printJob();
    job.settings()
            .pdfFilePath(Path.of("/tmp/page.pdf"))
            .paperSize(PaperSize.ISO_A4)
            .orientation(Orientation.PORTRAIT)
            .enablePrintingBackgrounds()
            .apply();
    tell.proceed(pdf);
});

// 开关内置 PDF 查看器（关闭后打开 PDF 链接将触发下载）
engine.plugins().settings().disablePdfViewer();
```

### DevTools 开发者工具

```java
// 获取远程调试地址（需在 EngineOptions 中配置 remoteDebuggingPort）
browser.devTools().remoteDebuggingUrl().ifPresent(System.out::println);

// 打开或隐藏 DevTools 窗口
browser.devTools().show();
browser.devTools().hide();
```

### 扩展、拼写检查、自动填充与屏幕捕获

* **解包 Chrome 扩展** *（需补丁 CEF）*：

  ```java
  Extension ext = engine.profiles().defaultProfile().extensions()
          .install(Path.of("/path/to/unpacked-extension"));
  ```

* **拼写检查**：

  ```java
  browser.spellChecker().enable();
  ```

* **自动填充存储** *（需补丁 CEF）*：`profile.userDataProfiles()`、`profile.creditCards()` 与 `profile.passwordStore()` 提供同步增删查清接口，配置 `userDataDir` 后跨重启持久化。

* **屏幕与窗口捕获**：通过 `browser.screenCapture()` 枚举屏幕/窗口并响应页面的 `navigator.mediaDevices.getDisplayMedia(...)` 请求。macOS 使用前需在系统设置中授予 **屏幕录制** 权限。

---

## 10. 打包分发、代码签名、回归测试与排障

### 运行独立示例工程

完成 Java 模块安装（`cd java && mvn install -DskipTests`）并准备好平台原生 JAR 或本地编译的 `vlxhost` 后，直接运行任一示例：

```bash
cd samples/swing-browser
mvn compile exec:exec -Dexec.args="https://example.com"
```

若不打包平台二进制 JAR、直接使用本地编好的宿主，只需在启动参数中附加 `-Dvlxwebview.host=/path/to/vlxhost`。同样方式适用于 `javafx-browser`、`swt-browser`、`jface-browser` 与 `compose-browser`。

### 运行自动化校验与三平台回归

1. **静态预检（`preflight`）**（检查 Java/C++ 协议常量一致性、core 零依赖声明与 11 个 CEF 补丁 SHA-256）：

   ```bash
   python3 tools/quality/run.py preflight --output target/quality/preflight-check
   ```

2. **三平台全量回归脚本（`tools/regress.py`）**：

   ```bash
   # macOS（使用补丁 CEF 宿主时加 --patched）
   JAVA_HOME=/path/to/jdk17 python3 tools/regress.py --patched

   # Linux 无头 X11 环境
   LANG=C.UTF-8 LANGUAGE=en_US:en xvfb-run -a -s "-screen 0 1600x1000x24" \
     python3 tools/regress.py --java-home /path/to/jdk17 --patched

   # 仅运行指定验收套件
   python3 tools/regress.py --java-home /path/to/jdk17 --only NavigationAcceptance,CookieStoreAcceptance
   ```

   Windows 控制台会话运行方式、沙箱不可用验收与手工测试清单详见 [`docs/testing.md`](testing.md)。

### macOS 应用打包与代码签名清单

* `vlxhost` 已关闭 Chromium 的 `MacAppCodeSignClone` 特性，不会在每次启动时往 `$TMPDIR/../X/` 留下 bundle 克隆。
* `vlxhost.app` 可直接嵌套放入外层 `.app` 包中（如 `MyApp.app/Contents/app/webview/vlxhost.app`），宿主会自动将 CEF 的 `main_bundle_path` 与 `framework_dir_path` 解析为自身 bundle 路径。
* **切勿使用 `codesign --deep`。** 必须严格按以下顺序**由内而外**签名：
  1. `vlxhost.app/Contents/Frameworks/` 下的全部 Helper `.app`
  2. `Chromium Embedded Framework.framework`
  3. `vlxhost.app/Contents/Frameworks/libvlxwebview-mac.dylib`（供 SWT `HARDWARE_ACCELERATED` 模式加载）
  4. `vlxhost.app` 本身
  5. 外层主应用 `.app`
* 若外层 Java 启动器启用了 **Hardened Runtime**，请使用与 JVM **相同的 Team ID** 对 `libvlxwebview-mac.dylib` 签名，或为 JVM 添加 `com.apple.security.cs.disable-library-validation` 权限项。

### 常见故障排查

| 现象 | 原因与处理 |
| --- | --- |
| `MissingDependencyException: Host executable not found` | 未找到宿主：请设置 `-Dvlxwebview.host=/path/to/vlxhost`、配置 `EngineOptions.chromiumDir(...)`，或在 classpath 引入对应平台的二进制 JAR（`vlx-webview-mac-arm` / `-win64` / `-linux64`）。 |
| Linux 下沙箱启动失败 | 确认系统允许普通用户 user namespaces（`kernel.unprivileged_userns_clone=1` 且未被 AppArmor 策略拦截），或在受限容器环境显式调用 `EngineOptions.newBuilder(...).disableSandbox()`。 |
| macOS 运行 SWT 卡死或启动崩溃 | 启动 JVM 时必须添加 `-XstartOnFirstThread` 参数。 |
| Linux Wayland 会话下 SWT `HARDWARE_ACCELERATED` 不可用 | 启动 JVM 时设置环境变量 `GDK_BACKEND=x11`，使 SWT 与 Chromium 通过 XWayland 嵌入。 |
| 返回 `"The current engine does not support this capability"` | 当前使用的是官方预编译 CEF；如需自动填充存储、拼写检查 API、扩展或 macOS 离屏 `<select>`，请通过 `native/host/cef-build/` 构建并安装补丁 CEF。 |
| 在事件回调中调同步方法抛 `IllegalStateException` | 不可在控制通道读线程或同步事件回调内调用阻塞式 `Browser`/`Engine` 同步方法；请投递到工作线程或改用 `*Async()` / 回调重载。 |
| 排查原生宿主崩溃或启动报错 | 查看 `<实例目录>/host.log`（异常信息 `EngineInitializationException` 中会直接给出日志路径）。 |
