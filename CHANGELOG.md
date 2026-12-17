# Changelog

All notable changes to **CarPlayLegacy44** are documented in this file.

> **Upstream lineage**: CarPlayLegacy44 is forked from [F-e-n-y-x/CarLink](https://github.com/F-e-n-y-x/CarLink) (built on [shihabal3amri/DiPlay](https://github.com/shihabal3amri/DiPlay) and [shilapi/xcertplay](https://github.com/shilapi/xcertplay)). Full historical commit logs remain intact in Git history.

---

## [Unreleased]

---

## [0.1.8] - 2026-12-18

### 性能优化（面向 Android 4.3 / 4.4 旧车机）
- **原生 ARM + 运行时 NEON 加速（`liblegacy_fast.so`）**：为 `armeabi-v7a` 启用完整 ARM 指令模式（`LOCAL_ARM_MODE := arm`），新增 4 路 ARM NEON ChaCha20 实现并通过 `/proc/self/auxv` 检测 `HWCAP_NEON` 运行时自动启用，配合原地 AEAD 解密 JNI 显著降低热路径 CPU 占用。
- **视频解码零拷贝帧缓冲池**：新增有界 `VideoFramePool`（6 槽位 × ≤512 KB），在缓冲池内直接原地解密视频帧并送入 `MediaCodec`，大幅减少 Dalvik GC 抖动，同时在 API < 20 设备上不再创建无用的 `TextureView`。
- **异步缓冲诊断日志与单遍脱敏**：`SessionLogFile` 升级为 8 KB 缓冲写入与 `O(1)` 原子 `renameTo` 轮转，统一异步诊断日志管道，默认过滤高频 iAP2 杂项日志，日志抽屉隐藏时跳过界面文本格式化。
- **无线冷启动提速**：缓存 MFi 证书与私钥读取结果，将 Bonjour 服务启动与蓝牙 RFCOMM 连接并行执行，缩短盲等与轮询间隔，并将启动自检与初始化移出主线程。
- **实车性能遥测与分析工具**：新增 `WIRELESS_TIMING` 阶段打点、`PERF video.rx/decode` 管线耗时、每 10 秒 Dalvik `PERF sys` 指标，以及配套日志对比脚本 `scripts/perf/analyze.py`（支持 `--compare`）。

### 自动化与无感连接
- **事件驱动自动连接与双层重试**：新增蓝牙 ACL 连接与亮屏唤醒触发（`AutoConnectTriggerReceiver`），手动断开后记住暂停状态，支持快重试（`5s / 10s / 20s`）与蓝牙门控长守候（`60s`）双层自动恢复。
- **零配置自动选机与热点自愈**：自动识别蓝牙别名并优先选择当前已连接的 iPhone（避免误选旧的未连接 `iPhone`）；缺失热点配置时自动读取车机热点参数，SSID 不一致时自动刷新并修复。
- **开机自启加固**：新增 `/proc/sys/kernel/random/boot_id` 与单调时钟防抖以应对 Android 4.4 车机冷启动时钟复位；补充 MTK/快启广播与蓝牙 `STATE_ON` 兜底唤醒，兼容 STR 休眠恢复与拦截标准开机广播的车机固件；页内“连接自检”支持直接查看开机广播状态。
- **定时夜间模式与可选静默后台连接**：新增 `NightModePolicy`（默认 `18:30–06:30` 自动切换 CarPlay 深色模式）；提供按需手动开启的“静默后台连接”（`DiPlaySessionService` 连接成功后自动切到前台，并加固冷启动等待蓝牙与热点轮询逻辑）。

### 车机横屏 UI 与投屏体验
- **横屏座舱风格重设计**：采用 API 18 兼容的 `StateListDrawable` 控件重构首页与设置页；首页采用双栏横屏布局，集成状态卡片、状态标签、“一键全开”自动化预设（自动连接 + 自动开热点 + 车机启动后打开）、快捷控制与差量刷新；设置页采用分组卡片与实时“立即重连”横幅。
- **投屏界面与快捷悬浮球**：新增 4 步无线连接进度卡与可折叠诊断日志抽屉、首帧 `180 ms` 平滑淡出、行车中途重连提示条、Android 4.4 `IMMERSIVE_STICKY` 沉浸全屏，以及可开关的边缘快捷悬浮球（`CarPlayQuickAssistView`）。
- **已挂载 U 盘查看与日志预览**：设置页“诊断与日志”新增 **「查看已挂载 U 盘」**，可实时查看当前挂载的 U 盘/存储路径、可写/只读状态、文件系统与可用空间，支持刷新、导出到指定 U 盘及只读浏览导出日志。

### 问题修复
- **应用名称统一显示为 `CarPlayLegacy44`**：移除 `:common` 多语言资源中的旧 `DiPlay` 覆盖并显式声明桌面入口标签，全语言环境下均正确显示为 `CarPlayLegacy44`。
- **修复一键导出日志到 U 盘只建空目录未写文件**：容忍 Android 4.4 FAT32 / exFAT / FUSE 驱动在 `fsync` 时抛出 `SyncFailedException`，改用 8 KiB 流式校验避免 Dalvik 内存峰值，失败时自动清理空目录；扩展深层车机 U 盘挂载路径与文件系统识别，优先写入外部可写 U 盘并逐级回退。
- **修复“一键全开”开机后未自动打开首页**：取消“一键全开”默认开启静默后台连接，确保车机启动后直接拉起界面并自动连接。
- **优化“选择 iPhone”蓝牙设备列表**：已连接设备置顶排序并标注 `✓` 与 `（已连接）`。

> **升级提示**：如车机此前在 `0.1.8.beta` 上点击过旧版“一键全开”，覆盖升级至 `0.1.8` 后请再点击一次“一键全开”（或手动确认“静默后台连接”已关闭）。

---

## [0.1.8.beta2] - 2026-12-13

### 修复
- **修正安装后应用名称显示为 `DiPlay`**：清理 `:common` 中 `values-zh-rCN` 与 `values-uk` 的旧 `app_name` 覆盖，统一标记 `app_name` 为不可翻译的 `CarPlayLegacy44`，并为桌面入口 `LegacyHomeActivity` 显式声明应用名称；中文与全部语言环境下均正确显示为 `CarPlayLegacy44`。
- **修复开启“一键全开”后车机重启未自动启动**：
  - “一键全开”不再默认开启“静默后台连接”，改为开启 **打开时自动连接 + 自动开热点 + 车机启动后打开**，确保开机可见拉起首页并自动连接；“静默后台连接”改为按需手动开启，并加固其冷启动等待蓝牙、轮询热点与失败重试逻辑。
  - 开机广播防抖新增 `/proc/sys/kernel/random/boot_id` 与单调时钟校验，避免 Android 4.4 车机冷启动时钟复位导致跨重启误去重。
  - 补充 MTK/快启广播及蓝牙 `STATE_ON` 兜底唤醒（仅在同时开启开机自启与自动连接、非前台且非刚启动时触发），覆盖 STR 休眠唤醒及部分拦截 `BOOT_COMPLETED` 的车机固件；页内“连接自检”新增开机广播状态回显。
- **修复一键导出日志到 U 盘只建空文件夹未写文件**：
  - 容忍 Android 4.4 FAT32 / exFAT / FUSE U 盘驱动在 `fsync` 时抛出 `SyncFailedException`，不再因此删除已写入的有效日志；改用 8 KiB 流式逐字节校验避免大日志触发 Dalvik 内存峰值；真正写入失败时自动清理本次新建的空目录。
  - 扩展常见车机深层 U 盘挂载路径与文件系统识别（如 `/mnt/usb_storage/USB_DISK0/udisk0`、`/udisk*`、`ntfs-3g` 等），优先外接可写 U 盘（排在 `/mnt/media_rw/*` 之前），依次尝试全部可写 U 盘、Android 4.4+ 外接存储应用目录与内部共享存储，并记录跳过路径的失败原因。

### 新增与优化
- **查看已挂载 U 盘与文件浏览**：设置页“诊断与日志”新增 **「查看已挂载 U 盘」** 入口，可实时查看当前挂载的 U 盘/存储路径、可写/只读状态、文件系统与可用空间，支持刷新磁盘、导出到指定 U 盘以及只读浏览目录与预览导出的日志文本。
- **优化首次自动选机与蓝牙设备列表**：自动选机读取蓝牙别名并优先选择当前已连接的 iPhone，避免在已有其他已连接设备时误选旧的未连接 `iPhone`；“选择 iPhone”弹窗按已连接优先排序并标注 `✓` 与 `（已连接）`。

> **升级提示**：如车机此前在 `0.1.8.beta` 上点过旧版“一键全开”，覆盖安装本版本后请再点一次“一键全开”（或手动确认“静默后台连接”已关闭）。

---

## [0.1.8.beta] - 2026-12-12

### Performance
- **Async buffered diagnostic logging & single-pass redaction**: 8 KB buffered `SessionLogFile`, `O(1)` atomic `renameTo` rotation, unified async logging, default iAP2 chatter filtering, and skipped UI log formatting while the drawer is hidden.
- **Native ARM + runtime NEON ChaCha20 (`liblegacy_fast.so`)**: enabled `LOCAL_ARM_MODE := arm` for `armeabi-v7a`, added 4-block ARM NEON ChaCha20 with `/proc/self/auxv` `HWCAP_NEON` detection, stack AAD copy, and single-pin in-place AEAD open.
- **Zero-copy pooled video pipeline**: added bounded `VideoFramePool` (6 slots × ≤512 KB), in-place AEAD decryption into pooled buffers, direct `MediaCodec` input copy, and eliminated unused `TextureView` creation on API < 20.
- **Faster wireless cold start**: cached MFi certificate/key, parallelized Bonjour startup with Bluetooth RFCOMM connect, shortened blind settle/poll waits, and moved bootstrap/self-check off the UI thread.
- **Field telemetry & analyzer**: added `WIRELESS_TIMING` milestones, `PERF video.rx/decode`, 10s Dalvik `PERF sys` metrics, and `scripts/perf/analyze.py` (`--compare`).

### Automation
- **Event-driven auto-connect & two-tier retry**: added Bluetooth ACL + screen-on triggers (`AutoConnectTriggerReceiver`), persisted manual-disconnect pause, and fast (`5s/10s/20s`) + Bluetooth-gated watch (`60s`) retry tiers.
- **Zero-config setup & hotspot self-heal**: auto-selects an unambiguous paired iPhone, auto-reads missing car hotspot profiles, and auto-refreshes saved hotspot settings on SSID mismatch.
- **Optional silent background connect & auto night mode**: added opt-in background connect (`DiPlaySessionService` promotes to foreground once active) and `NightModePolicy` (default `18:30–06:30` scheduled dark mode).

### UI / UX
- **Landscape cockpit redesign**: redesigned `LegacyHomeActivity` (two-column landscape layout, status hero + chips, one-tap "一键全开" automation preset, quick controls, diff-guarded refresh) and `LegacySettingsActivity` (grouped cards + live "立即重连" banner) using API 18-safe `StateListDrawable` controls.
- **Polished projection host**: added 4-step connection progress card with collapsible diagnostic log drawer, `180 ms` smooth first-frame fade-out, mid-drive reconnecting banner, API 19 `IMMERSIVE_STICKY` fullscreen, and toggleable edge quick-assist pill (`CarPlayQuickAssistView`).

---

## [0.1.7] - 2026-12-07

### Changed
- Transformed the repository into a standalone open-source project dedicated to Android 4.3 / 4.4 (API 18/19) CarPlay head units: **CarPlayLegacy44** (`com.carplaylegacy44.app`).
- Promoted `:mobile`, `:common`, `:shared`, and `:jmdns` to repository root and removed API 25+ Jetpack Compose / Android Auto modules.
- Defaulted `:common` to the verified Android 4.3/4.4 `aopus` audio policy and `:shared` to NDK `23.2.8568313` (`APP_PLATFORM=android-18`).
- Added bilingual documentation (`README.md`, `README_EN.md`), full upstream attribution (`THIRD_PARTY_NOTICES.md`, `LICENSES/`), in-app About credits, `scripts/build.sh`, and GitHub Actions CI (`.github/workflows/ci.yml`).

### Added
- **Car Bluetooth Audio mode** (`Settings → Audio → 声音走车机蓝牙（仅画面与触控）`): sets `disableAudioOutput` so music, navigation, and call audio stay on the head unit's native Bluetooth link while the app handles video and touch only.
- **Native C/JNI fast path (`liblegacy_fast.so`)**: RFC 8439 ChaCha20-Poly1305 AEAD decryption for AirPlay streams (dramatically reducing Dalvik CPU & GC pressure) and POSIX TCP keepalive configuration (`SO_KEEPALIVE`, `TCP_KEEPIDLE`, `TCP_KEEPINTVL`, `TCP_KEEPCNT`) for API 18/19 sockets.

### Fixed
- **Reopening active CarPlay from Home**: tapping "打开 CarPlay" while a session is already connected now cleanly brings `CarPlayHostActivity` back to the foreground (`FLAG_ACTIVITY_REORDER_TO_FRONT`) without requiring a disconnect/reconnect cycle.
- **Wireless disconnect & recovery hardening**: improved half-open TCP detection, tolerant audio-stall and RTSP heartbeat thresholds, and automatic reconnect resilience during driving.
- **Dalvik video & buffer smoothness**: reduced hot-path allocations and tuned video frame handling for 32-bit ARM Android 4.4 head units.
