# 项目自带的 ripgrep（workspace_search 加速组件）

这里放的是 `workspace_search` 用的 ripgrep 二进制，**不依赖 OpenCode 缓存或系统 PATH**。

## 当前包含

| 平台 | 路径 | 版本 | 来源 |
|---|---|---|---|
| Windows x64 (MSVC) | `win-x64/rg.exe` | 16.0.0 | [BurntSushi/ripgrep v16.0.0](https://github.com/BurntSushi/ripgrep/releases/tag/16.0.0) `ripgrep-16.0.0-x86_64-pc-windows-msvc.zip` |

压缩包 SHA-256：`f418ae83e63046a94a7b5f3a44bf3a169f66e689164856ecee02547131c73931`。
同目录的 `COPYING` / `LICENSE-MIT` / `UNLICENSE` 为上游许可证原文（ripgrep 为 MIT / Unlicense 双许可）。

## 运行时怎么找

`WorkspaceRipgrep` 的解析顺序（见 `WorkspaceRipgrep#start`）：

1. `agent.workspace.search.ripgrep-path`（或环境变量 `AGENT_WORKSPACE_SEARCH_RIPGREP_PATH`）显式配置；
2. 项目自带目录：`<工作目录>/tools/ripgrep/<平台>/rg(.exe)`，平台目录按当前 OS/架构取
   `win-x64` / `linux-x64` / `linux-arm64` / `macos-x64` / `macos-arm64`；
3. 系统 PATH 里的 `rg` / `rg.exe`。

都没找到或正则不兼容时，自动回退 Java 扫描实现，功能不受影响。
容器镜像在 `Dockerfile` 的运行时阶段 `apk add ripgrep`，Linux 容器不需要额外放二进制。

## 更新 / 补其他平台

- Windows 更新：从上游 Releases 下载 `ripgrep-<version>-x86_64-pc-windows-msvc.zip`，解压替换
  `win-x64/rg.exe` 与许可证文件，并更新本文件里的版本与 SHA-256。
- 其他平台：放到对应 `<平台>/` 目录（文件名 `rg`，Linux/macOS 需 `chmod +x`），
  或不用放二进制、由部署环境装 ripgrep 走 PATH。
- 不想用子进程：配置 `agent.workspace.search.engine=java` 即可强制内置 Java 扫描。
