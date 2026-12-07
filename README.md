# Chiaki-NG Android — PlayStation 5 / PS4 局域网超低延迟 Android 串流客户端

[![License: AGPL v3](https://img.shields.io/badge/License-AGPL%20v3-blue.svg)](COPYING)
[![Android](https://img.shields.io/badge/Android-7.0%2B%20(API%2024%2B)-3DDC84?logo=android&logoColor=white)](android/app/build.gradle)
[![ABI](https://img.shields.io/badge/ABI-arm64--v8a%20%7C%20x86__64-informational)](android/app/build.gradle)
[![Build & Release](https://github.com/meruchan0623/chiaki-ng-android/actions/workflows/android-release.yml/badge.svg)](https://github.com/meruchan0623/chiaki-ng-android/actions/workflows/android-release.yml)
[![Latest Release](https://img.shields.io/github/v/release/meruchan0623/chiaki-ng-android?display_name=tag&label=Release)](https://github.com/meruchan0623/chiaki-ng-android/releases/latest)

**Chiaki-NG Android** 是一款专为 **PlayStation 5 (PS5)** 与 **PlayStation 4 (PS4)** 打造的开源 Android Remote Play 客户端（支持手机、平板、安卓掌机与 Android TV）。它在原生串流协议栈、ARM64 NEON 硬件加速、MediaCodec 零拷贝与低延迟解码、OpenGL ES 3.0 实时画质增强（含 **AMD FSR 1.0** 与 10-bit PQ HDR）、**Oboe + libopus** 超低延迟音频管线，以及 **DualSense 有线/蓝牙触觉反馈与自适应扳机** 等方面进行了全链路深度工程优化——**可能是目前全网功能最全、最流畅的局域网内 PS5 串流器**。

> **关键词 / Keywords**：PS5 串流、PlayStation 5 Remote Play Android、PS4 局域网串流、安卓 PS5 串流器、DualSense 触觉反馈、自适应扳机、FSR 1.0、120Hz 动态刷新率、10-bit HDR、零拷贝渲染、超低延迟串流、开源免费、Chiaki-NG Android。

---

## 目录

- [核心亮点](#核心亮点)
- [功能全景](#功能全景)
  - [1. 底层协议栈与 ARM64 原生性能优化](#1-底层协议栈与-arm64-原生性能优化)
  - [2. 超低延迟音视频解码管线](#2-超低延迟音视频解码管线)
  - [3. 零拷贝、OpenGL ES 3.0 着色器与画质预设](#3-零拷贝opengl-es-30-着色器与画质预设)
  - [4. DualSense / DualShock 手柄、触觉反馈与人体工学触控](#4-dualsense--dualshock-手柄触觉反馈与人体工学触控)
  - [5. 统一主机大厅、电源管理与 PSN 登录注册](#5-统一主机大厅电源管理与-psn-登录注册)
  - [6. 连接驾驶舱、实时遥测与多配置管理](#6-连接驾驶舱实时遥测与多配置管理)
- [下载与安装](#下载与安装)
- [快速上手](#快速上手)
- [技术架构与目录结构](#技术架构与目录结构)
- [从源码构建](#从源码构建)
- [测试与质量验证](#测试与质量验证)
- [常见问题（FAQ）](#常见问题faq)
- [致谢与原作者说明](#致谢与原作者说明)
- [开源许可证](#开源许可证)

---

## 核心亮点

| 维度 | 核心能力 | 实际体验价值 |
| :--- | :--- | :--- |
| **极速协议栈** | ARM64 NEON GF/XOR 加速、Cauchy FEC 矩阵缓存、0 ms FEC 早冲刷、`recvmmsg` 批量收包、2 MB Socket 缓冲 + DSCP EF 优先级、OpenSSL `EVP_CIPHER_CTX` 复用、Senkusha MTU 缓存 | 显著降低局域网抖动、丢包恢复延迟与弱网掉帧，热路径零频繁堆分配 |
| **超低延迟解码** | MediaCodec 独立异步输入线程、Drop-to-IDR 瞬时恢复、厂商低延迟键（含联发科 `c2.mtk.*.lowlatency`）、立即呈帧、ADPF 性能提示线程调度 | 视频输入与网络收包彻底解耦，首帧更快、高码率 1080p60/HDR 依旧跟手 |
| **专业音频管线** | 原生 `libopus` 1.5.2 解码 + 64 KB 无锁 SPSC 环形缓冲 + Oboe Exclusive/Shared 自动回退 + 断流淡出平滑 + 耳机/蓝牙热插拔异步重连 | 极低音频延迟，切换蓝牙耳机或网络波动时不爆音、不卡死 |
| **画质增强与护眼** | 零拷贝 `SurfaceView` 直通 + OpenGL ES 3.0 管线：**FSR 1.0 (EASU + RCAS)**、CAS/RCAS 锐化、去色带、色彩微调、10-bit PQ HDR、6 套内置 + 20 套自定义画质预设 | 既可追求最低延迟零拷贝，也可一键开启掌机锐化、夜视、影院、空间超分 |
| **高刷动态调频** | `DynamicRefreshRateController`（120Hz 低延迟 / 均衡 / 自适应节流三档）+ 有效帧率与重复帧检测 | 自动贴合游戏帧率与屏幕刷新率，兼顾极致跟手与机身续航发热 |
| **满血 DualSense** | USB HID 与蓝牙 `0x31`/`0x32` 协议引擎：双频 3000 Hz 触觉波形合成、蓝牙自适应扳机模拟、陀螺仪/六轴、双指触控板、Android 12+ 灯条与震动集成 | 在安卓设备上完整释放 PS5 DualSense 手柄的震动、扳机阻尼与体感体验 |
| **现代交互体验** | Jetpack Compose 现代 UI、统一局域网/手动/PSN 主机聚合、一键唤醒/休眠、画中画（PiP）、连接驾驶舱排障、桌面快捷直连、内置 PSN WebView 登录 | 从注册配对到一键进游戏全程可视化，无需繁琐命令行即可完成配置 |

---

## 功能全景

### 1. 底层协议栈与 ARM64 原生性能优化

- **ARM64 NEON 硬件加速**：为 `gf-complete` / `jerasure` 启用 NEON Galois 域内核（`w4/w8/w16/w32/w64`）与 Release `-O3` 编译优化，并在 `lib/src/utils.h` 实现 64 字节展开的 NEON `xor_bytes`。
- **FEC 与帧处理加速**：线程安全 LRU 缓存 Cauchy FEC 编解码矩阵；消除逐帧全量 `memset` 清零开销；支持运行时可调的 **0 ms FEC 早冲刷（Early Flush）**，当源包 + 冗余包数量足够时立即解码，无需苦等窗口超时。
- **Takion 网络层零分配热路径**：Linux/Android 启用 `recvmmsg` 16 包批量接收（不支持时自动回退）、2 MB `SO_RCVBUF`、DSCP EF（`IP_TOS` / `IPV6_TCLASS`）与 `SO_PRIORITY=6` 高优先级标记；预分配 256 槽数据包对象池与 AV 条目池，反馈历史包改为栈分配。
- **加密与握手提速**：复用 OpenSSL `EVP_CIPHER_CTX` 实例加速 AES-128-GCM GMAC 与 AES-128-ECB 密钥流计算；`senkusha` 引入带 TTL 的对端 MTU 探测缓存，重连时单次探测即可验证上下行 MTU。
- **原子化运行时调优与帧节奏分析**：内置 `runtime_tuning` 原子参数系统（重排超时、FEC 早冲刷、音频预填充帧数、低延迟模式、音频后端、Oboe 共享模式、`recvmmsg` 开关）及 `video_cadence` 有效帧率/重复帧检测器。

### 2. 超低延迟音视频解码管线

- **解耦式 MediaCodec 视频管线**：将视频帧送入 MediaCodec 的操作从 Takion 网络接收线程移至独立异步输入线程，避免解码阻塞收包；支持丢帧直跳 IDR 快速恢复、`AMediaCodec_releaseOutputBufferAtTime` 立即呈帧、标准与厂商低延迟参数（包括 MediaTek 低延迟解码器识别）以及 H.264 / HEVC 合成自检。
- **原生 `libopus` + Oboe 音频管线**：通过 CMake `FetchContent` 内置编译 `libopus 1.5.2` 作为默认音频解码器（支持回退 MediaCodec）；采用无锁字节级 `SpscByteRingBuffer<65536>` 消除锁竞争；Oboe 支持 Exclusive → Shared 自动回退、Burst 对齐水位控制、欠载淡出平滑与异步设备热重连。
- **ADPF 线程调度与高速 JNI**：通过 `thread-tuning` 结合 `setpriority` 与 Android `APerformanceHint` (ADPF) 保障音视频与网络线程稳定调度；新增零分配基础类型快速通道 `sessionSetControllerStateFast` 降低手柄输入 JNI 开销，并配备 `scripts/verify_jni_signatures.py` 双向签名校验。

### 3. 零拷贝、OpenGL ES 3.0 着色器与画质预设

- **零拷贝直通渲染**：`SurfaceView` 零拷贝路径直接支持 `FIT`（适应）、`ZOOM_TO_FILL`（铺满）、`STRETCH`（拉伸）三种缩放比例。
- **高性能 OpenGL ES 3.0 管线**：静态 VAO/VBO、独立 `HandlerThread` 响应 `SurfaceTexture` 帧到达、Uniform 脏标记上传、无色彩调整时自动旁路，原生支持 **10-bit PQ HDR** EGL 配置与窗口输出。
- **丰富的实时画面滤镜**：支持 **AMD FSR 1.0（EASU 空间超分 + RCAS 锐化）**、CAS / RCAS 锐化、去色带（Debanding）、亮度/对比度/饱和度/伽马色彩调节。
- **6 套内置 + 20 套自定义画质预设**：开箱即用零拷贝、掌机锐化（Handheld Sharp）、夜视增强（Night Vision）、影院艳丽（Vivid Cinema）、护眼节流（Eye Throttle）、空间超分（Spatial FSR）预设，并支持保存与一键切换最多 20 套自定义配置。
- **动态刷新率与呈帧遥测**：`DynamicRefreshRateController` 支持 `LOW_LATENCY_120HZ`、`BALANCED`、`ADAPTIVE_THROTTLE` 三种模式（基于 `Surface.setFrameRate` 与显示模式平滑切换，带升降频防抖）；`GlPresentationMetrics` 实时统计 2 秒滑动到达帧率、平均/P95 本地等待时间、覆写帧数与提交耗时。

### 4. DualSense / DualShock 手柄、触觉反馈与人体工学触控

- **全功能 DualSense / DualShock HID 引擎**：同时支持 **USB HID（`0x02`）** 与 **蓝牙（`0x31` 含 CRC-32、`0x32` 波形报告）**；内置 USB 热插拔与权限管理、独立 I/O 线程，以及摇杆/扳机/双指触控板/IMU 六轴解析。
- **触觉反馈与自适应扳机合成**：内置 `HapticsPcmRingQueue` 与双频 3000 Hz `DualSenseHapticBandAnalyzer` 波形合成器；通过 `BluetoothWaveformBatcher` 与 `BluetoothTriggerHapticsSynthesizer` 在蓝牙连接下也能还原 PS5 自适应扳机的段落阻力与脉冲反馈；适配 Android 12+ `LightsManager` 灯条与 `VibratorManager`。
- **智能设备识别与多源输入合并**：自动识别手柄型号与连接方式（USB / 蓝牙 / 系统映射），提供摇杆轴/按键映射、未捕获触控板误触过滤与线程安全的多源输入融合。
- **人体工学虚拟触控手柄**：面向手机与平板大屏深度优化的触控布局与几何模型，支持便捷触控操作与快捷菜单。

### 5. 统一主机大厅、电源管理与 PSN 登录注册

- **统一主机聚合**：将局域网自动发现主机、已注册主机、手动配置主机与 PSN 云端主机无缝融合，支持自定义主机别名、记忆上次可用 IP、单机专属画质预设及创建桌面快捷方式一键直连。
- **可靠的发现与电源控制**：`DiscoveryManager` 引入 `WifiManager.MulticastLock` 与定向广播解析，提升复杂路由环境下的局域网发现成功率；`LobbyPowerController` 支持局域网/云端多次重试唤醒及远程待机休眠（支持 PIN 弹窗与实时状态反馈）。
- **内置 PSN WebView 登录与现代注册向导**：集成 `PsnWebLoginActivity`（支持超时检测与系统浏览器回退），配合全新 Compose 界面的主机注册与手动主机编辑流程，大幅降低获取 PSN Account ID 的门槛。
- **智能屏幕方向策略**：`OrientationPolicy` 自动感知系统旋转锁定状态与平板设备形态，兼顾竖屏大厅与横屏串流体验。

### 6. 连接驾驶舱、实时遥测与多配置管理

- **连接驾驶舱（Nebula Connection Cockpit）**：分阶段展示唤醒、握手、加密协商、首帧解码进度；内置 `ConnectionErrorClassifier` 对连接失败进行精准归因并给出可执行的排查建议。
- **沉浸式串流保障**：支持 **画中画（PiP）**、后台保活模式、低延迟 `WifiLock`、持续性能模式（Sustained Performance Mode）与非缓冲输入分发。
- **实时诊断与遥测浮层**：展示滑动窗口丢包率（`RollingPacketLossWindow`）、有效 FPS、解码/提交/等待延迟、码率与硬件状态，一目了然定位网络或设备瓶颈。
- **多配置方案与完整导入导出**：支持多套 Profile 切换，以及包含运行时调优参数与着色器设置在内的完整配置 JSON 导入/导出与日志分享。

---

## 下载与安装

### 方式一：直接下载预编译签名 APK（推荐）

1. 前往本仓库的 **[Releases 页面](https://github.com/meruchan0623/chiaki-ng-android/releases)** 下载最新版本的 `chiaki-ng-android-*-release.apk`。
2. 在 Android 设备上允许“安装未知来源应用”，点击 APK 完成安装。
3. 最低系统要求：**Android 7.0 (API 24)** 及以上，支持 `arm64-v8a`（主流手机/平板/掌机）与 `x86_64`（模拟器/部分 x86 平板）。

> **说明**：Release APK 使用本项目持续一致的自签名证书构建，后续版本可直接覆盖升级而保留本地主机注册与设置数据。

---

## 快速上手

1. **开启主机远程游玩**：在 PS5 / PS4 进入 `设定 → 系统 → 远程游玩 → 启用远程游玩`。
2. **连接同一局域网**：确保 Android 设备与 PlayStation 主机处于同一局域网（强烈推荐主机插网线、移动端连 5GHz / Wi-Fi 6/7）。
3. **注册主机**：
   - 打开 Chiaki-NG Android，等待局域网自动发现主机（或点击 `+` 手动添加主机 IP）。
   - 在注册页中点击 **PSN 登录** 自动获取 `Account ID`（也可手动输入 Base64 格式的 Account ID）。
   - 在主机端进入 `远程游玩 → 关联设备` 获取 8 位 PIN 码，填入客户端完成配对。
4. **开始畅玩**：
   - 点击主机卡片即可唤醒并进入串流；在串流设置中可按需切换 **零拷贝（最低延迟）** 或 **FSR 1.0 / 掌机锐化** 等画质预设。
   - 使用 DualSense 手柄时，通过 **USB-C 有线直连** 或 **蓝牙配对** 即可启用震动、触觉反馈、自适应扳机与触控板功能。

---

## 技术架构与目录结构

```text
chiaki-ng-android/
├── android/                            # Android 客户端工程（Gradle, Kotlin, Jetpack Compose）
│   └── app/src/main/
│       ├── cpp/                        # JNI 桥接、MediaCodec 视频解码、libopus/Oboe 音频、SPSC 缓冲、ADPF 线程调优
│       └── java/com/metallic/chiaki/
│           ├── common/                 # Room 数据库、主机元数据、Preferences、Profile 与配置导入导出
│           ├── controller/             # DualSense/DualShock USB/BT HID 协议、双频触觉合成、手柄映射与触控几何
│           ├── discovery/              # 局域网主机发现（MulticastLock + 定向广播）
│           ├── lib/                    # Kotlin ↔ C/C++ JNI 绑定层
│           ├── main/                   # 统一大厅、电源控制（唤醒/休眠）、屏幕方向策略
│           ├── manualconsole/          # 手动主机编辑
│           ├── regist/                 # 主机配对与注册逻辑
│           ├── remote/                 # PSN OAuth 与远程穿透控制
│           ├── render/                 # 零拷贝 Surface、OpenGL ES 3.0（FSR 1.0/CAS/HDR）、动态高刷、画质预设
│           ├── runtime/                # 运行时调优存储、日志环、本地控制服务与调试桥
│           ├── session/                # 串流会话生命周期、多源输入合并、麦克风采集、诊断统计
│           ├── settings/               # 设置页面控制器
│           ├── stream/                 # 串流 Activity（PiP、WiFiLock、非缓冲输入）
│           └── ui/                     # Jetpack Compose 界面（大厅、设置、连接驾驶舱、遥测浮层、触控手柄、PSN 登录）
├── lib/                                # C 核心协议库（Takion、FEC、GKCrypt、Senkusha、FrameProcessor、RuntimeTuning）
├── cmake/                              # CMake 依赖脚本（libopus、OpenSSL、json-c、miniupnpc 等 ExternalProject）
├── third-party/                        # 第三方子模块（nanopb、jerasure、gf-complete、curl）
├── test/                               # 宿主机 C/C++ 单元测试（munit）与性能基准测试
├── scripts/                            # 工程校验脚本（如 verify_jni_signatures.py）
└── .github/workflows/                  # GitHub Actions 自动化构建与自签名 Release 流水线
```

---

## 从源码构建

### 环境要求

- **JDK 17**
- **Android SDK**（`compileSdk 35`、`targetSdk 35`、`minSdk 24`）
- **Android NDK** `28.2.13676358`
- **CMake** `3.22.1` 与 **Ninja**
- **Python 3**（需安装 `protobuf` 包，即 `import google.protobuf` 可用）与 **`protoc`** 编译器

### 构建步骤

```bash
# 1. 克隆仓库及所有子模块
git clone --recurse-submodules https://github.com/meruchan0623/chiaki-ng-android.git
cd chiaki-ng-android

# 2. 确保 Python protobuf 依赖与 protoc 可用（也可通过环境变量 CHIAKI_PYTHON / CHIAKI_PROTOC 指定路径）
python3 -m pip install protobuf

# 3. 编译 Debug APK
cd android
./gradlew assembleDebug

# 4. 编译 Release APK
./gradlew assembleRelease
```

### 可选：配置本地 Release 签名

在 `android/local.properties`（已加入 `.gitignore`，不会入库）中添加以下字段即可启用本地签名：

```properties
chiakiKeystore=/path/to/your-release.jks
chiakiKeystorePW=your_store_password
chiakiKeyAlias=your_key_alias
chiakiKeyPW=your_key_password
```

---

## 测试与质量验证

```bash
# 1. 运行 Android JVM 单元测试（涵盖手柄协议、蓝牙触觉/扳机、大厅电源、画质预设、性能对齐与设置迁移）
cd android
./gradlew testDebugUnitTest

# 2. 运行 Kotlin ↔ C JNI 签名 1:1 双向一致性校验
cd ..
python3 scripts/verify_jni_signatures.py
```

此外，项目在 `test/` 目录下包含面向宿主机的 C/C++ 单元测试套件（`chiaki-unit`）与性能基准测试（`chiaki-perf-bench`），用于验证协议解析、FEC 纠错、加解密、运行时调优参数与无锁 SPSC 环形缓冲。

---

## 常见问题（FAQ）

<details>
<summary><strong>1. 局域网无法自动发现 PS5 / PS4 怎么办？</strong></summary>

- 确认手机与主机位于同一网段（关闭路由器的 AP 隔离 / 访客网络限制，且未开启会劫持局域网路由的全局代理）。
- 确认主机端已开启 `设定 → 系统 → 远程游玩 → 启用远程游玩`。
- 若仍未出现，可点击大厅右上角手动添加主机 IP 地址直接连接。
</details>

<details>
<summary><strong>2. 如何获得最低的画面与操作延迟？</strong></summary>

- 优先让 PS5 通过千兆有线网线连接路由器，Android 设备使用 5GHz Wi-Fi（或 Wi-Fi 6/7）。
- 在画质预设中选择 **Zero-Copy（零拷贝）** 模式，刷新率策略选择 **120Hz 低延迟**，并保持音频后端为默认的原生 **libopus + Oboe**。
</details>

<details>
<summary><strong>3. DualSense 的触觉反馈和自适应扳机需要如何开启？</strong></summary>

- **USB-C 有线直连**：插上手柄并授予 Android USB 设备访问权限即可获得最完整的原生 HID 触觉、自适应扳机、六轴陀螺仪与触控板体验。
- **蓝牙无线连接**：配对连接后，客户端内置的蓝牙 `0x31`/`0x32` 波形与扳机合成引擎会自动工作，可在设置页查看手柄实时连接状态并调节强度。
</details>

<details>
<summary><strong>4. 什么是 16 KB 页面对齐支持？</strong></summary>

- 本项目原生库已通过 `-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON` 与 `-Wl,-z,max-page-size=16384` 编译链接，全面兼容 Android 15+ 新一代 16 KB 内存页设备。
</details>

---

## 致谢与原作者说明

本项目基于优秀的开源 PlayStation Remote Play 生态构建，特此向以下原作者与开源贡献者致敬：

- **Chiaki 原作者**：[Florian Märkl (thestr4ng3r)](https://github.com/thestr4ng3r) 及其逆向工程与开源实现 [Chiaki](https://git.sr.ht/~thestr4ng3r/chiaki)。
- **chiaki-ng 原作者与维护者**：[streetpea](https://github.com/streetpea) 及 [chiaki-ng](https://github.com/streetpea/chiaki-ng) 开源社区全体贡献者。
- **核心开源依赖**：[Google Oboe](https://github.com/google/oboe)、[Xiph libopus](https://opus-codec.org/)、[OpenSSL](https://www.openssl.org/)、[Jerasure](https://github.com/streetpea/jerasure) & [GF-Complete](https://github.com/streetpea/gf-complete)、[nanopb](https://github.com/nanopb/nanopb)、[curl](https://github.com/curl/curl) 与 [AMD FidelityFX FSR 1.0](https://gpuopen.com/fidelityfx-superresolution/) 算法思路。

---

## 开源许可证

本项目遵循 **GNU Affero General Public License v3.0 (AGPL-3.0)** 协议（附 OpenSSL 链接例外条款）开源。详情请参阅 [COPYING](COPYING) 与 [LICENSES/AGPL-3.0-only-OpenSSL.txt](LICENSES/AGPL-3.0-only-OpenSSL.txt)。
