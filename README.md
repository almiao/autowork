# 闪录（ShanLu）

为荣耀（MagicOS）安卓手机打造的极简、高可靠个人语音采集 App 与可插拔云端处理 API 服务。

核心闭环：**一键开录（10 分钟分段防丢 + 熄屏保活）→ 手机直传 S3/火山 TOS → 商业 ASR 自动转写 → 本地声纹认人 → 提交独立数据仓库 `almiao/voice-notes` 的 `transcripts/` → 自动触发下游事件 / AI 复盘**。

> 本仓库为**纯代码仓库**（Android 客户端、Python 服务端与文档）；个人语音逐字稿（`transcripts/`）、AI 深度笔记（`notes/`）、周度复盘（`insights/`）及仓库级分析技能（`/analyze-voice`、`/weekly-review`）已独立拆分至私有知识库 [`almiao/voice-notes`](https://github.com/almiao/voice-notes)，避免日常功能开发与云端自动归档产生 Git 冲突。

---

## 目录结构

- `android/`：荣耀安卓客户端（原生 Kotlin + Jetpack Compose + Room + WorkManager）
- `server/`：轻量 Python FastAPI + SQLite 服务端（四层可插拔 Provider：S3/Local 存储、腾讯云/火山豆包 ASR、GitHub 存档、HMAC Webhook + 本地 3D-Speaker 声纹识别）
- `docs/design.md`：架构设计、状态机与 v1 HTTP API 接口契约
- `docs/ops.md`：运维与 Agent 操作手册（事后标人入声纹库、声纹管理、VPS 运维与到期备忘）
- `.github/workflows/android-build.yml`：GitHub Actions 自动单测与 APK 构建工作流

---

## 快速构建与部署

### 1. 安卓客户端（`android/`）

```bash
cd android
gradle testDebugUnitTest assembleDebug
# 产物: android/app/build/outputs/apk/debug/app-debug.apk
```

也可在 GitHub 仓库的 **Actions → Build Android APK** 云端一键构建下载 APK。

### 2. 云端服务端（`server/`）

```bash
cd server
uv sync --extra dev
uv run pytest -v
```

VPS 部署步骤与 `systemd` / Nginx / Caddy 样例见 [server/README.md](server/README.md)。
