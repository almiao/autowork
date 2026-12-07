# 闪录（ShanLu）

为荣耀（MagicOS）安卓手机打造的极简、高可靠个人语音采集 App 与可插拔云端处理 API 服务。

核心闭环：**一键开录（10 分钟分段防丢 + 熄屏保活）→ 手机直传 S3/火山 TOS → 商业 ASR 自动转写 → 提交本仓库 `transcripts/` Markdown → 自动触发下游事件（GitHub Actions / Webhook）**。

---

## 目录结构

- `android/`：荣耀安卓客户端（原生 Kotlin + Jetpack Compose + Room + WorkManager）
- `server/`：轻量 Python FastAPI + SQLite 服务端（四层可插拔 Provider：S3/Local 存储、商业 ASR/Mock、GitHub 存档、HMAC Webhook）
- `transcripts/`：云端语音转写 Markdown + JSON 归档目录（按 `YYYY/MM/` 自动写入）
- `notes/`：单次录音 AI 深度分析笔记（通过 `/analyze-voice` 一键增量生成）
- `insights/`：周度跨对话复盘与工作建议（通过 `/weekly-review` 一键生成）
- `.agents/skills/`：Antigravity 仓库级一键工作流 Skill（`analyze-voice`、`weekly-review`）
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
