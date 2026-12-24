<div align="center">

# MicMask Plus

<p align="center">
  <img src="docs/screenshots/micmask-plus-logo.png" width="180" alt="MicMask Plus 标志">
</p>

适用于 Android 的实时 RVC 变声软件，是 [Taocrypt/MicMask](https://github.com/Taocrypt/MicMask) 的个人 fork，针对 MediaTek 设备优化。

<p>
  <a href="https://github.com/danzfadlullah/MicMask-Plus/releases/latest"><img src="https://img.shields.io/badge/version-1.0.2-1f6feb?style=flat-square" alt="Version 1.0.2"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B%20%7C%20arm64--v8a-3ddc84?style=flat-square" alt="Android 8.0+ arm64-v8a">
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-555555?style=flat-square" alt="GPL-3.0 License"></a>
</p>

**English** · [Bahasa Indonesia](README.id.md) · **中文**

[与上游的变化](#与上游的变化) · [安装](#安装) · [首次运行](#首次运行) · [硬件与 NPU](#硬件与-npu-状态) · [构建](#构建) · [许可证与致谢](#许可证与致谢)

</div>

> 单人维护的个人 fork，不是社区发行版。上游的修复可能会滞后；如需官方版本，请使用 [Taocrypt/MicMask](https://github.com/Taocrypt/MicMask)。

## 与上游的变化

| 区域 | MicMask Plus |
| --- | --- |
| 语言 | 英文为基础语言（`app/src/main/assets/i18n/`）。印尼语（`id.json`）和简体中文（`zh.json`）按英文键值存储，除非手动更改，否则应用遵循系统语言。 |
| 运行模式 | 需要 Shizuku 或 ROOT。已移除普通扬声器回退模式，未获授权时直接提示授权，不再回退。 |
| 内置模型仓库 | 首次启动按顺序预置两个仓库（`PresetRepos.kt`）：上游 `cnb.build/taocrypt/MicMask`，随后是本 fork 的备份发行版（`models-v1`）。 |
| 首次运行向导 | 下载缺失的核心模型，在 ORT、NEON 和 NPU 路径上对延迟 / 均衡 / 质量预设进行基准测试，并应用你选择的选项。 |
| 实验开关 | 开启实验或 NPU 选项时，会打开一个列出利弊的警告对话框，并提供每项功能“不再询问”的选项（`ExperimentalSpecs.kt`）。 |
| 歌曲翻唱 | 新增翻唱页面（`CoverPage.kt`），使用 `Kim_Vocal_2.onnx`（UVR MDX-Net）在设备端分离人声，按需从 Hugging Face 下载并进行 SHA-256 验证。 |
| 日志 | 日志导出在 ZIP 归档旁写入纯文本 `.log` 副本（`LogPlainExport.kt`），无需解压即可阅读。 |
| 文档 | `docs/manual.md` 已翻译成英文，并从本 fork 获取。 |
| 更新 | 应用内混合更新器（`Updater.kt`）：稳定频道跟踪带版本的 `v*` 发行版，开发频道通过 `update.json` 和 `build_stamp` 跟踪滚动的 `dev-build` 构建，安装前进行 SHA-256 验证。 |
| Tailscale 插件 | 插件发行版（`ts-plugin-v0.1.0` 和 `ts-plugin-v0.1.1`）已镜像到本仓库，并重写了清单 URL。 |
| 身份 | 显示名为 **MicMask Plus**。当前版本为 `1.0.2`（与上游 `2.x` 分开），`versionCode` 为单调递增的 `210`，包 ID 为 `com.danzfadlullah.micmask`，因此更新可保留应用数据和 Shizuku 授权。 |

## 安装

从 [GitHub Releases](https://github.com/danzfadlullah/MicMask-Plus/releases/latest) 获取最新稳定版 APK（也可在 **关于 → 更新频道** 内切换到滚动的 [`dev-build`](https://github.com/danzfadlullah/MicMask-Plus/releases/tag/dev-build) 频道）。所有 CI 构建均使用同一稳定密钥库签名，因此更新可直接覆盖现有构建：

- **稳定版下载：** [app-release.apk (v1.0.2)](https://github.com/danzfadlullah/MicMask-Plus/releases/download/v1.0.2/app-release.apk)（仅 arm64-v8a）
- **滚动开发版下载：** [app-release.apk (dev-build)](https://github.com/danzfadlullah/MicMask-Plus/releases/download/dev-build/app-release.apk)
- **要求：** Android 8.0+（`minSdk 26`；Shizuku 注入需要 Android 10+）、arm64-v8a 设备，以及 [Shizuku](https://shizuku.rikka.app/) 或 ROOT。

模型**未**打包进 APK。在应用内从预置仓库下载，或在 [docs/models-backup.md](docs/models-backup.md) 中手动查看备份文件。

## 首次运行与使用

<details>
<summary>快速入门清单（4 步）</summary>

1. 安装 [app-release.apk](https://github.com/danzfadlullah/MicMask-Plus/releases/download/v1.0.2/app-release.apk) 并授予麦克风权限。
2. 启动 Shizuku（或授予 ROOT），并在提示时批准 MicMask Plus。
3. 让首次运行向导获取核心模型（`hubert_dyn8.onnx`、`rmvpe_q8.onnx`、`atri_net_g_t1024_q8.onnx`，以及流式合成器）并运行基准测试。选择想要应用的预设。
4. 选择音色，如有需要设置音高偏移，然后开始变声。建议佩戴耳机以防止扬声器反馈。

有关完整参数、路由选项和故障排除，请阅读 [英文用户手册](docs/manual.md)（参阅 [常见问题与故障排除](docs/manual.md#faq-and-troubleshooting)）。

</details>

<details>
<summary>备份模型与歌曲翻唱模型</summary>

上游仓库（`https://cnb.build/taocrypt/MicMask`）仍是主要模型来源。本 fork 托管两个单独的参考：

- **核心 RVC 备份（`models-v1`）：** 7 个文件与原始文件字节一致，附带 SHA-256 校验和和恢复步骤，见 [docs/models-backup.md](docs/models-backup.md)。
- **人声分离（`Kim_Vocal_2.onnx`）：** 由设备直接从 `aaatmy/uvr-mdx-net-onnx`（Hugging Face，`CoverModel.kt`）下载，并在使用前按预期大小（`66759214` 字节）和 SHA-256 进行校验。权重未在此仓库中重新分发。

ATRI 声音模型（`atri48` / `atri_net_g`）属于 ANIPLEX.EXE / Frontwing。仅供个人测试使用，不得重新分发或出售。

</details>

## 硬件与 NPU 状态

- **目标设备：** Infinix X6857（联发科天玑 7300 / MT6878，Android 16）。
- **声码器与 RMVPE 音高：** 目标设备上运行联发科 NPU 路径。
- **联发科 NPU 上的 HuBERT：** 正在 `main` 上积极迭代（`MtkHubert.kt` 使用深度可分卷积均值归一化，`eps` 缩放 x16，缓存键 `mtkhub6`，以及与 CPU 的中位数余弦校验）。若校验失败或 NPU 更慢，推理将自动回退到 CPU。
- **隔离操作测试：** 联发科 NPU 算子二分查找探针位于 [`npu-probe`](https://github.com/danzfadlullah/MicMask-Plus/tree/npu-probe) 分支，使 `main` 保持仅应用。

<details>
<summary>计划工作与未决事项</summary>

- 完成 Dimensity 7300 上 HuBERT NPU 的速度与准确性验证（`mtkhub6` 与 CPU 回退）。
- 继续优化设备端歌曲翻唱工作流（分离、RVC 转换和混回）。
- 保持英文手册与翻译键（`id.json`、`zh.json`）随功能变化同步。

</details>

## 构建

GitHub Actions 是主要构建路径，因为 ARM64 主机无法直接运行 x86_64 Android NDK 工具链。

```bash
# 滚动开发版构建
gh workflow run fork-build.yml --ref main -R danzfadlullah/MicMask-Plus -f channel=dev

# 与 app/build.gradle.kts 中 versionName 匹配的稳定版发布
gh workflow run fork-build.yml --ref main -R danzfadlullah/MicMask-Plus -f channel=stable
```

<details>
<summary>CI 运行内容与本地构建要求</summary>

[`fork-build.yml`](.github/workflows/fork-build.yml) 工作流安装 JDK 17、Android SDK 37、NDK `28.2.13676358` 和 CMake `3.22.1`，然后运行：

```bash
./gradlew --no-daemon --parallel --build-cache :app:assembleRelease :app:testDebugUnitTest -PsigningProps=signing.properties
```

如果在 GitHub Secrets 中配置了 `MICMASK_DEBUG_KEYSTORE`，CI 会使用该稳定调试密钥库对发布 APK 进行签名，然后再覆盖 `dev-build` 发布资产。本地构建需要相同的 JDK、SDK 和 NDK 版本，并且仅针对 `arm64-v8a`。

</details>

## 许可证与致谢

MicMask Plus 是 [Taocrypt/MicMask](https://github.com/Taocrypt/MicMask) 的 GPL-3.0 fork。所有上游致谢、第三方许可证和归属声明均保留在 [NOTICE.md](NOTICE.md) 和 [LICENSE](LICENSE) 中。

仅使用你自己的声音或你已获许可使用的声音。不要使用本应用进行未经授权的冒充、诈骗或非法内容。
