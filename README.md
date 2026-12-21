# FXFG MPV Player

基于 mpv / libmpv 的 Android 视频播放器，重点功能是通过 **Frayxel（FXFG）Vulkan Compute** 在播放时实时生成中间帧（2×～6× 插帧），同时支持本地文件夹、WebDAV 媒体库、网络链接播放以及 mpv 自定义配置。

## 功能亮点

### 实时插帧（Frayxel FXFG）

- 使用 [Frayxel](https://github.com/shiquc/Frayxel-Frame-Generation) 的 Vulkan Compute 实时流接口（`FXRT_FLOW`），在 mpv 离屏渲染之后、上屏之前插入过渡帧。
- 内置 `libfxfg-android.so` 与 SPIR-V 着色器。
- 支持倍率：2× / 3× / 4× / 5× / 6×，也可选择「自动」。
- 支持以下可调项：
  - 着色器变体：`FXRT_STANDARD` / `FXRT_PERFORMANCE`
  - 光流分辨率：全分辨率 / 半分辨率（`FXRT_HALF_FLOW`）
  - 宽域运动搜索：`FXRT_WIDE_MOTION`
  - GPU 计时诊断：`FXRT_TIMING`（输出光流与融合阶段 GPU 耗时）
  - Bypass 直通对比：跳过生成，只显示最新真实帧，便于 A/B 对比
- 通过 `AHardwareBuffer` 捕获 mpv 输出，Frayxel 生成帧后经 Vulkan swapchain 呈现到 SurfaceView；已处理横竖屏尺寸与旋转适配。
- 播放信息面板会显示源帧率、实际呈现帧率、生成帧数、延迟以及（开启计时后的）GPU 光流/融合耗时。
- 可选的「实时帧率胶囊」浮层：显示 `源帧率→实际帧率`，位置可选四角/上下居中。

### 媒体库与播放

- **本地文件夹**：通过系统 SAF 授权目录作为媒体源。
- **WebDAV**：可添加多个连接，支持匿名访问与 Basic 认证，密码使用 Android Keystore 的 AES-GCM 密钥加密保存；支持测试连接、浏览、搜索、刷新。
- **网络链接**：直接输入视频 URL 播放。
- **历史记录**：记录播放地址与进度，支持续播。
- 播放内核：libmpv
- 播放控制：播放/暂停、拖动进度、倍速、字幕切换、音轨切换、屏幕旋转、上一集/下一集。
- 手势操作：
  - 单击：显示/隐藏控制栏
  - 双击：播放/暂停
  - 长按：临时 2× 播放
  - 水平滑动：快进/快退
  - 左侧竖直滑动：亮度；右侧竖直滑动：音量

### 自定义与扩展

- **自定义宏**：把任意 mpv 命令保存为屏幕按钮，支持开关型宏（绑定到某个 mpv 属性，如 `glsl-shaders`）、排序、JSON 导入/导出。
- **内置 Anime4K 预设宏**：快速放大、清晰、降噪、清除滤镜、截图、循环当前、查看着色器、mpv 统计信息。
- **mpv.conf 编辑**：可在设置页直接编辑、保存、恢复默认；修改后可「保存并重载内核」。
- 主题：动态取色、浅色/深色模式。

### 诊断与稳定性

- 应用内诊断日志：支持查看最新日志、导出全部日志，导出时会对 Authorization/Cookie/Token 等敏感字段做脱敏。
- 原生崩溃捕获：`libfxfg-android.so` 安装信号处理器，把 native 崩溃报告和日志写入应用私有目录。
- 原生打断时保留 `session.open` 标记，用于提示上次异常退出。

## 使用的开源项目

| 项目 | 来源 / 依赖 | 用途 | 许可 |
| --- | --- | --- | --- |
| **libmpv-android** | Maven `dev.jdtech.mpv:libmpv:1.1.0`（[jarnedemeulemeester/libmpv-android](https://github.com/jarnedemeulemeester/libmpv-android)） | Android 上的 mpv 播放内核 | GPL-3.0-or-later（打包了 mpv 的 AAR，分发时请注意 GPL 义务） |
| **mpv** | 由 libmpv-android 打包 | 视频解码、渲染、字幕、OSD、宏命令 | GPLv2+ / LGPLv2.1+（取决于构建配置） |
| **Frayxel / Frayxel-Android** | 上游 [shiquc/Frayxel-Frame-Generation](https://github.com/shiquc/Frayxel-Frame-Generation)，Android 移植位于同级目录 `../Frayxel-Android` | Vulkan Compute 实时帧生成（FXRT_FLOW） | MIT |
| **Anime4K** | [bloc97/Anime4K](https://github.com/bloc97/Anime4K) GLSL 着色器，内置在 `app/src/main/assets/shaders/Anime4K/` | 动漫放大 / 降噪 / 锐化后处理（通过 mpv `glsl-shaders`） | MIT |
| **Jetpack Compose / Material 3 / AndroidX** | Google Maven | 界面与生命周期 | Apache-2.0 |
| **OkHttp** | Maven `com.squareup.okhttp3:okhttp:4.12.0` | WebDAV 网络请求 | Apache-2.0 |
| **Kotlin Coroutines** | Maven `org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1` | 异步任务 | Apache-2.0 |

## 许可证

本项目采用 **GNU General Public License v3.0 or later**（`GPL-3.0-or-later`）发布，完整条款见 [LICENSE](LICENSE)。

由于项目依赖 `dev.jdtech.mpv:libmpv:1.1.0`（GPL-3.0-or-later），分发 APK 时请遵守 GPLv3 的对应源码提供义务，并保留上表中的第三方组件版权与许可声明。Frayxel、Anime4K 使用 MIT 许可，OkHttp、AndroidX 使用 Apache-2.0 许可，均与 GPLv3 兼容。
