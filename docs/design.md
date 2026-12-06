# AutoWork 个人语音采集与云端自动转写架构设计

## 1. 目标与核心链路

为荣耀（MagicOS）安卓手机打造的极简、高可靠个人语音采集客户端与云端处理 API 服务，面向 **30 分钟至 2 小时+ 长录音**（会议、访谈、课程等），实现：

```
极速一键开录 (10 分钟分段防丢 + 熄屏保活)
   │  结束时本机 MediaMuxer 毫秒级无损合并为单个 .m4a
   ▼
后台直传火山引擎 TOS（预签名 Multipart 分片续传，不经过 1GB VPS）
   │
   ▼
VPS 服务端 (Python FastAPI + SQLite，部署于 www.envready.icu)
   │  签发 TOS 临时读取 URL → 火山引擎豆包录音文件识别大模型（中英混合 + 说话人分离 + 时间戳）
   ▼
独立私有 GitHub 仓库（Obsidian 兼容 Markdown：YAML frontmatter + 原始逐字稿）
   ├──► 下游通道 A：GitHub Actions（Push 自动触发摘要/待办/归档）
   └──► 下游通道 B：服务端可选标准 HTTP Webhook（HMAC-SHA256 签名 + 失败重试）
```

---

## 2. 关键架构决策

1. **10 分钟分段防丢 + 本机无损合并**
   - 录音期间每 **10 分钟** 自动安全封口一个独立 `.m4a`（AAC-LC, 单声道, 16kHz, 48kbps, ~21MB/小时）并无缝切入下一段。
   - 即使 MagicOS 强杀进程或手机突然断电，最多只损失当前未封口的最后几秒；下次打开 App 自动扫描孤儿片段并提示/自动恢复合并。
   - 正常停止（或崩溃恢复）后，使用 Android 原生 `MediaExtractor` + `MediaMuxer` 在本地零重编码合并为单一 `.m4a` 文件，既确保数据防丢，又让豆包 ASR 对整场录音做统一转写，保持**全局说话人 ID 一致**。
2. **多种极速触发 + 熄屏录音**
   - **桌面小组件（Widget）**：点击直接开始/停止录音并显示实时状态。
   - **下拉控制中心快捷磁贴（Quick Settings Tile）**：锁屏/任意界面下拉一步触发开录或停止。
   - **桌面长按 App 快捷方式（Launcher Shortcut）**：直接进入录音。
   - **启动即录音（可选，默认可在设置一键开启）**：点桌面图标打开 App 即刻自动开录。
   - **系统分享导入（Share Sheet `ACTION_SEND`）**：从微信、系统录音机等直接分享音频进入同一条上传转写队列。
   - **熄屏稳定录音**：`ForegroundService`（`foregroundServiceType="microphone"`）+ `PARTIAL_WAKE_LOCK` + 锁屏通知栏「暂停 / 继续 / 停止」快捷操作 + 来电自动暂停与挂断续录 + 荣耀 MagicOS 电池优化/后台自启动一键设置引导。
3. **无服务端可用与自动上传开关**
   - **默认开启自动上传**（Wi-Fi 与 4G/5G 均可立即上传，设置中可切「仅 Wi-Fi 自动上传」）。
   - 支持**关闭自动上传**开关：在云端服务尚未部署或无网测试阶段，可先作为高可靠分段熄屏录音机独立使用，待服务端就绪后再开启自动上传或手动一键补传历史录音。
4. **1GB VPS 低占用与零大流量**
   - 手机通过服务端签发的预签名 URL **直传火山引擎 TOS**，音频字节完全不经过 1GB 代理 VPS。
   - 服务端仅处理 KB 级元数据、TOS 签名、异步轮询豆包 ASR、读写 GitHub Contents API 与分发 Webhook。
5. **状态机与防静默失败**
   - 手机端 Room 持久化全链路状态：
     `RECORDING` → `MERGING` → `LOCAL_ONLY` / `PENDING_UPLOAD` → `UPLOADING` → `UPLOADED` → `TRANSCRIBING` → `COMMITTING` → `COMPLETED` / `FAILED`
   - 本地列表直观显示当前阶段、上传百分比、失败原因与一键重试；确认云端 `COMPLETED` 后默认保留本地音频 **7 天**自动清理（天数可配置，设为 `0` 表示永不自动清理）。
   - 事后在 App 补充标题/标签/备注，自动同步更新云端记录及 GitHub 对应 Markdown 的 YAML frontmatter。

---

## 3. 客户端 ↔ 服务端 HTTP API 契约（v1）

- **Base URL**：例如 `https://www.envready.icu/voice-api`（App 设置页可配，支持自定义子域名或路径前缀）
- **鉴权**：所有接口（`/health` 除外）请求头携带 `Authorization: Bearer <API_TOKEN>`
- **时间格式**：统一 ISO-8601 UTC 字符串（如 `2026-12-06T09:30:00Z`）

### 3.1 健康检查
`GET /api/v1/health`
```json
{ "status": "ok", "version": "1.0.0" }
```

### 3.2 创建录音任务并初始化 TOS 分片上传
`POST /api/v1/recordings`

Request:
```json
{
  "client_id": "rec_20261206_171500_a1b2c3",
  "recorded_at": "2026-12-06T09:15:00Z",
  "duration_sec": 3720,
  "file_size_bytes": 22345678,
  "mime_type": "audio/mp4",
  "file_ext": "m4a",
  "source": "app_record",
  "title": "",
  "tags": [],
  "note": "",
  "part_size_bytes": 5242880
}
```
Response (`200 OK` — 幂等支持相同 `client_id` 重试):
```json
{
  "recording_id": "rec_20261206_171500_a1b2c3",
  "status": "PENDING_UPLOAD",
  "upload": {
    "mode": "multipart",
    "upload_id": "tos_multipart_upload_id",
    "storage_key": "recordings/2026/12/rec_20261206_171500_a1b2c3.m4a",
    "part_size_bytes": 5242880,
    "parts": [
      { "part_number": 1, "presigned_url": "https://..." },
      { "part_number": 2, "presigned_url": "https://..." }
    ]
  }
}
```
> 若音频体积 ≤ `part_size_bytes`（如短录音 ≤ 5MB），服务端也可返回 `mode: "single"` 与单个 `presigned_url`（`parts` 仅 1 项），客户端兼容单次 PUT 与 Multipart PUT 两种模式。

### 3.3 通知上传完成并触发云端转写
`POST /api/v1/recordings/{recording_id}/complete-upload`

Request:
```json
{
  "upload_id": "tos_multipart_upload_id",
  "parts": [
    { "part_number": 1, "etag": "\"abc123...\"" },
    { "part_number": 2, "etag": "\"def456...\"" }
  ]
}
```
Response:
```json
{
  "recording_id": "rec_20261206_171500_a1b2c3",
  "status": "TRANSCRIBING",
  "storage_uri": "s3://bucket-name/recordings/2026/12/rec_20261206_171500_a1b2c3.m4a"
}
```

### 3.4 查询任务状态（单个 / 批量）
- `GET /api/v1/recordings/{recording_id}`
- `POST /api/v1/recordings/batch-status` — Body: `{ "recording_ids": ["..."] }`

Single Item Response:
```json
{
  "recording_id": "rec_20261206_171500_a1b2c3",
  "status": "COMPLETED",
  "error_stage": null,
  "error_message": null,
  "github_path": "transcripts/2026/12/2026-12-06_171500_a1b2c3.md",
  "github_url": "https://github.com/owner/repo/blob/main/transcripts/2026/12/2026-12-06_171500_a1b2c3.md",
  "storage_uri": "s3://bucket-name/recordings/2026/12/rec_20261206_171500_a1b2c3.m4a",
  "speakers_count": 3,
  "updated_at": "2026-12-06T10:25:12Z"
}
```

### 3.5 重试云端失败阶段（转写 / GitHub 写入 / Webhook）
`POST /api/v1/recordings/{recording_id}/retry`
Response: 返回最新任务状态对象。

### 3.6 更新元信息（标题 / 标签 / 备注）并同步更新 GitHub Frontmatter
`PATCH /api/v1/recordings/{recording_id}/metadata`

Request:
```json
{
  "title": "产品需求评审",
  "tags": ["会议", "Q4"],
  "note": "重点确认了荣耀端分段时长为10分钟"
}
```
Response: 返回最新任务状态对象（含更新后的 `updated_at`）。

---

## 4. GitHub Markdown 存档格式规范

路径：`transcripts/YYYY/MM/YYYY-MM-DD_HHMMSS_<short_id>.md`

```markdown
---
id: rec_20261206_171500_a1b2c3
title: "产品需求评审"
recorded_at: 2026-12-06T17:15:00+08:00
duration_sec: 3720
speakers_count: 3
tags:
  - 会议
  - Q4
note: "重点确认了荣耀端分段时长为10分钟"
storage_uri: "s3://bucket-name/recordings/2026/12/rec_20261206_171500_a1b2c3.m4a"
source: app_record
asr_provider: volcengine_doubao
---

# 产品需求评审

## Transcript

**[00:00:02] Speaker 1:** 大家好，我们今天开始评审...

**[00:00:18] Speaker 2:** 好，我先同步一下移动端进展...
```
