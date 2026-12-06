# 闪录（ShanLu）云端处理 API 服务

为 1GB 内存 Linux VPS（`www.envready.icu`）量身打造的极轻量 Python FastAPI + SQLite 服务：
- 常驻内存约 **50–70 MB**（`systemd` 硬限 `MemoryMax=256M`，单 worker，不干扰代理）。
- 手机直传 S3 兼容对象存储（默认火山引擎 TOS），音频字节不经过 VPS。
- 四层可插拔 Provider 全由 `.env` 配置切换：
  - `STORAGE_BACKEND`: `s3`（通吃火山 TOS / R2 / 阿里 OSS / MinIO / AWS）或 `local`（零对象存储兜底）
  - `ASR_PROVIDER`: `volcengine_doubao`（豆包录音文件大模型）或 `mock`（零成本联调）
  - `GITHUB_TOKEN`: 配置后自动提交私有仓库 Markdown，并支持手机事后改标题/标签/备注自动同步 frontmatter
  - `WEBHOOK_URLS`: 可选 0..N 个 HMAC-SHA256 签名下游事件通知（带失败重试）

---

## 本地快速试跑与测试

```bash
cd server
uv sync --extra dev
uv run pytest -v
```

本地零密钥体验（使用 `local` 存储 + `mock` 转写）：

```bash
cd server
API_TOKEN=test-token PUBLIC_BASE_URL=http://127.0.0.1:8787 uv run uvicorn app.main:app --host 0.0.0.0 --port 8787
```

---

## 部署到 1GB Linux VPS（`www.envready.icu`）

```bash
# 1. 同步代码到 VPS
sudo mkdir -p /opt/shanlu
# 将 server/ 目录传到 /opt/shanlu/server

# 2. 创建虚拟环境并安装依赖（推荐 uv，极快且省内存）
cd /opt/shanlu/server
python3 -m venv .venv
.venv/bin/pip install --no-cache-dir -e .

# 3. 准备 .env（生成高熵 Token 并填入火山 TOS / 豆包 ASR / GitHub PAT）
cp .env.example .env
openssl rand -hex 32   # 填入 API_TOKEN，同时填到荣耀手机「闪录」设置页
nano .env

# 4. 配置 systemd 服务
sudo cp deploy/shanlu-api.service /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now shanlu-api
sudo systemctl status shanlu-api

# 5. 在现有 Nginx 或 Caddy 中挂上 /voice-api/ 反代
# 参考 deploy/nginx-envready.conf.example 或 deploy/caddy-envready.conf.example

# 6. 验证
curl -s https://www.envready.icu/voice-api/api/v1/health
```
