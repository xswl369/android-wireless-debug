# 安卓无线调试（ADB over Wi-Fi）自动配对

一个开箱即用的 **Android 无线调试自动配对组件**：App 在手机上直接用内置 adb key 完成
「无线调试 → 使用配对码配对设备」的自动配对（等价于电脑端 `adb pair <ip>:<port> <6位码>`），
配对成功后在同一台手机上建立免 PC 的 **ADB shell 控制通道**（等价于 `adb shell`）。

**不需要电脑、不需要 root、不需要安装任何额外程序**，所有协议全部在手机本地完成。

---

## 功能特性

- 🔑 **纯 Java SPAKE2 配对协议**：逐行对照 AOSP BoringSSL 实现，Android 11+ 全机型可用
- 📱 **免 PC 自动配对**：录屏授权后自动打开配对页，OCR 识别 6 位配对码与配对端口并自动配对
- 🧠 **多端口发现**：mDNS（NsdManager + 原生 socket 双实现）、监听端口并发扫描、IPv4/IPv6 双栈
- 💬 **ADB shell 控制通道**：STLS 升级 → TLS1.3（客户端证书）→ shell 身份执行任意命令
- 🖥️ **屏幕读取（无截屏方案）**：uiautomator dump / dumpsys 文本 / 窗口视图层级多级兜底
- 🚀 **Shizuku 通道（可选）**：内置 Shizuku Manager + starter，支持免授权执行高权限命令
- 🧩 **组件化**：核心功能封装为 Android Library（wirelessdebug 模块），几行代码接入自己的 App

---

## 工作原理（小白也能看懂）

1. 你点击「一键自动配对」→ App 请求屏幕录制权限（首次）
2. App 自动打开「设置 → 开发者选项 → 无线调试」页面
3. 后台截屏 + OCR 识别页面上的 **6 位配对码** 与 **配对端口**
4. App 用内置的 adb key 与手机 adbd 完成 **SPAKE2 配对**（等价于 `adb pair`）
5. 配对成功后 App 直连无线调试端口，通过 **ADB shell 协议** 控制手机（等价于 `adb shell`）

> 全程数据不出手机，不需要电脑，不需要 USB 线。

---

## 目录结构

```
android-wireless-debug/
├── wirelessdebug/                  ← 核心库模块（要打包/引用的就是它）
│   └── src/main/java/com/wirelessdebug/
│       ├── WdbContext.java         ← 库上下文持有者（宿主 App 初始化）
│       ├── PairState.java          ← 配对状态持久化
│       └── service/
│           ├── Spake2.java         ← 纯 Java SPAKE2（BoringSSL 对照实现）
│           ├── AdbClient.java      ← adb 协议客户端（STLS/TLS1.3/明文 AUTH）
│           ├── AdbPairClient.java  ← 无线调试配对客户端（adb pair）
│           ├── AdbShellController.java ← 免 PC shell 控制通道（mDNS/扫描/连接）
│           ├── ScreenOcr.java      ← 屏幕 OCR（Tesseract）
│           ├── ShizukuController.java / ShizukuDevice.java / ShizukuAutoStart.java / ShizukuBootstrap.java
│           ├── PairCaptureService.java   ← 配对录屏前台服务（Android 14+ 必需）
│           └── ControlForegroundService.java
├── demo/                           ← 演示 App（可直接运行）
│   └── src/main/java/com/wirelessdebug/demo/
│       ├── MainActivity.java       ← 主界面（一键配对/连接检测/shell 测试）
│       ├── PairPipActivity.java    ← 自动配对 PIP 界面（录屏 + OCR + 手动兜底）
│       ├── AutoPairScript.java     ← 自动配对流程编排
│       └── DeviceSetupManager.java ← 首次使用引导弹窗 + 配对执行
├── tools/start_shizuku.bat         ← PC 端 Shizuku 启动辅助脚本
├── gradle/wrapper/                 ← Gradle 构建工具（无需自己装）
├── build.gradle
├── settings.gradle
└── README.md
```

---

## 一、小白入门：直接运行 Demo（约 5 分钟）

### 第 1 步：安装 Android Studio
- 下载安装 [Android Studio](https://developer.android.com/studio)（官网免费）
- 首次启动会自动安装 Android SDK，一路下一步即可

### 第 2 步：下载本项目
- 本页面点绿色 **Code** 按钮 → **Download ZIP** → 解压
- （或者命令行：`git clone https://github.com/<你的用户名>/android-wireless-debug.git`）

### 第 3 步：用 Android Studio 打开
1. 打开 Android Studio → 点 **Open**（打开现有项目）
2. 选择解压后的 **android-wireless-debug** 文件夹 → OK
3. 首次打开会自动下载依赖（需要网络，耐心等几分钟），右下角进度条走完即可

### 第 4 步：运行
1. 手机开启「开发者选项」→「USB 调试」（需要 Android 11 及以上）
2. Android Studio 顶部选你的手机 → 点绿色 ▶ 运行按钮
3. 手机上打开「无线调试助手」App
4. 点击 **「一键自动配对」**，允许屏幕录制
5. App 会自动打开无线调试设置页，你只需点开「无线调试」开关并进入「使用配对码配对设备」页面
6. 看到配对码后 App 自动识别并配对，配对成功自动回到主界面 ✅
7. 点 **「检测无线调试连接」** 验证 shell 通道，点 **「执行测试命令」** 查看 `getprop` 输出

> 首次使用会弹配对引导说明，请先阅读说明再操作；全程无需电脑。

---

## 二、集成到你自己已有的 App（约 10 分钟）

### 方式 A：拷贝模块（推荐，最简单）

1. 把本项目里的 **wirelessdebug** 文件夹整个复制到你项目根目录
2. 打开你的 `settings.gradle`，加入模块：

```groovy
include ':app'
include ':wirelessdebug'   // 新增这一行
```

3. 在你 App 模块的 `build.gradle` 里加依赖：

```groovy
dependencies {
    implementation project(':wirelessdebug')
}
```

4. 在你的 `Application.onCreate()` 里初始化：

```java
public class MyApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        WdbContext.init(this);
    }
}
```

### 方式 B：引入源码（不想建模块）

直接把 `wirelessdebug/src/main/java/com/wirelessdebug/` 下的源码拷进你的项目，并在 `build.gradle` 加：

```groovy
dependencies {
    implementation 'androidx.appcompat:appcompat:1.6.1'
    implementation 'org.conscrypt:conscrypt-android:2.5.2'
    implementation('com.github.adaptech-cz:Tesseract4Android:4.8.0') {
        exclude group: 'com.github.adaptech-cz.Tesseract4Android', module: 'tesseract4android-openmp'
    }
}
```

同时把 `wirelessdebug/src/main/assets/`（`shizuku/` 与 `tessdata/`）复制到你的 `app/src/main/assets/` 下。

### 最小接入代码（三处改动）

```java
// 1. 一键自动配对（Activity 内）
AutoPairScript.start(this);

// 2. 手动执行 shell 命令（任意线程，自动连接 + 自动重试）
AdbShellController.Result r = AdbShellController.exec("getprop ro.build.version.release");
if (r.ok) {
    Log.d("MyApp", r.output);   // 输出内容
}

// 3. 配对状态
boolean paired = PairState.isPaired(context);
```

> 权限与前台服务已写在 wirelessdebug 模块的 AndroidManifest.xml 里，会自动合并进你的 App。

---

## 三、API 文档

### AutoPairScript（自动配对流程）

| 方法 | 说明 |
| --- | --- |
| `start(Activity)` | 一键启动配对流程：录屏授权 → 自动打开无线调试页 → OCR 识别配对码 → 自动配对 |
| `shouldRepair(Context)` | 是否需要（重新）配对（未配对或设备侧拒绝内置 key） |
| `guideIfNeeded(Activity)` | 需要配对时弹引导框，否则不打扰 |
| `onPaired(Context)` | 配对成功收尾：标记已配对 + 后台验证控制通道 |

### AdbShellController（免 PC shell 控制通道）

| 方法 | 说明 |
| --- | --- |
| `ensureConnected()` | 确保无线调试通道已连接（mDNS/扫描 + STLS 握手，耗时数秒） |
| `isConnected()` | 当前是否已连接 |
| `exec(String cmd)` | 以 shell 身份执行命令，返回 `Result{ok, output}`（失败自动重连一次） |
| `execFresh(String cmd)` | 新连接执行单条命令后断开（输出严格对应本次命令） |
| `findPairPort(Context)` / `scanPairPort()` | 发现无线调试配对端口（mDNS / 端口扫描） |
| `isAuthRejected()` | 设备侧是否拒绝过内置 key（授权失效/被撤销） |

### AdbPairClient（配对协议客户端）

| 方法 | 说明 |
| --- | --- |
| `pair(String host, int pairPort, String code)` | 执行配对（阻塞，需后台线程），自动尝试 IPv4/IPv6 回环地址 |

### Spake2（纯 Java SPAKE2，无任何依赖）

| 方法 | 说明 |
| --- | --- |
| `newClient()` / `newServer()` | 创建 Alice（客户端）/ Bob（服务端）实例 |
| `generateMsg(byte[] password)` | 生成 32 字节 SPAKE2 消息 |
| `processMsg(byte[] theirMsg, int maxOut)` | 处理对端消息，返回 64 字节密钥材料 |
| `selfTest()` | 自检（向量 + 密钥一致性 + 错误密码不一致） |

### 其他

| 类 | 说明 |
| --- | --- |
| `AdbClient` | 极简 adb 协议客户端（CNXN/AUTH/OPEN/WRTE/CLSE + STLS 升级 TLS1.3） |
| `ScreenOcr` | 截屏 OCR（screencap → Tesseract eng），`captureAndOcr()` / `findTextPoint(text)` |
| `ShizukuController` | Shizuku 通道（`exec(...)` / `isAvailable()` / `hasPermission()`） |
| `ShizukuDevice` | 基于 shell 的设备操作：tap / swipe / inputText / openApp / screenDump / tapText |
| `ShizukuBootstrap` | 内置 Shizuku 资产释放 + 自动启动 + 授权请求 |
| `PairState` | 配对状态持久化（`isPaired` / `markPaired` / `clear`） |

---

## 四、常见问题（FAQ）

**Q1：点击「一键自动配对」没有反应？**
检查是否已授予屏幕录制权限（首次会弹系统授权框，允许即可）；若之前点了「拒绝」，去系统设置 → 应用 → 权限里手动开启，再重试。

**Q2：提示「未发现配对端口」？**
先打开「设置 → 开发者选项 → 无线调试」开关，再进入「使用配对码配对设备」页面，让页面停留在显示 6 位配对码的状态，App 会自动识别。

**Q3：配对成功后执行命令还是失败？**
- 确认「无线调试」开关仍处于开启状态（配对 ≠ 保持连接，关闭无线调试后连接会断开）
- 在 App 里点「检测无线调试连接」重新建立通道
- 若设备侧撤销过授权（无线调试列表里删除了本 App 的 key），需要重新配对

**Q4：支持哪些 Android 版本？**
Android 11（API 30）及以上支持无线调试；`minSdk 24`，低版本走明文 AUTH 兜底。

**Q5：为什么 App 需要屏幕录制权限？**
仅用于自动识别配对页上的 6 位配对码与配对端口（OCR），识别完成即自动配对；你也可以在配对界面手动输入配对码，不使用录制。

**Q6：构建报错 / Sync 失败？**
- 确认本机已装 JDK 17 和 Android SDK
- 确认网络能访问 google()、mavenCentral() 与 jitpack.io
- Gradle 首次构建需下载依赖，请耐心等待

**Q7：内置的 adb key 是什么？**
`assets/shizuku/adbkey` + `adbcert.pem` 是 App 自己的 adb 身份（RSA 2048 + 官方格式客户端证书），
与电脑上的 `~/.android/adbkey` 等价。**请勿在多个设备间混用同一把 key 来规避安全风险**；
需要更换时用 OpenSSL 重新生成并替换这两个文件即可。

**Q8：Shizuku 有什么用？可不可以不用？**
Shizuku 是可选的高权限通道（不需要 root）。不装 Shizuku 时，ADB shell 通道已覆盖绝大多数
设备操作（input/am/uiautomator/settings）；Shizuku 用于执行需要更高权限的命令。

---

## 五、开源协议与致谢

- 本项目：**Apache License 2.0**（见 LICENSE 文件），可自由商用
- SPAKE2 实现：对照 [BoringSSL](https://boringssl.googlesource.com/boringssl) `spake25519.c` 逐行移植
- 无线调试配对协议：Android 官方 `adb pair` 协议（[AOSP](https://android.googlesource.com/platform/packages/modules/adb)）
- OCR 引擎：[Tesseract4Android](https://github.com/adaptech-cz/Tesseract4Android)
- Shizuku：[Shizuku](https://github.com/RikkaApps/Shizuku)（RikkaApps）
- TLS 客户端：[Conscrypt](https://github.com/google/conscrypt)
