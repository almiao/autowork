# 闪录（ShanLu）运维与 Agent 操作手册

供本人与后续 AI Agent 直接查阅执行的低频操作速查表（不含任何明文密钥）。

---

## 1. 线上服务概览

- **公网 HTTPS 地址**：`https://www.envready.icu:8443`
- **健康检查**：`curl -sS https://www.envready.icu:8443/api/v1/health`
- **SSH 别名**：`shanlu-vps`（HostDare 2 vCPU / 2 GB RAM）
- **部署路径**：`/opt/shanlu/server`（隔离 Python 3.11 位于 `/opt/shanlu/python`，静态 `ffmpeg` 位于 `/opt/shanlu/bin/ffmpeg`，声纹模型位于 `/opt/shanlu/models/3dspeaker_campplus.onnx`）
- **Systemd 服务**：`shanlu-api.service`（独立监听 8443，使用 `/etc/letsencrypt/live/www.envready.icu/` 证书，**严禁干扰 443 端口的 `trojan-go` 及 8090 端口的 `/root/server/server.py`**）
- **归档仓库**：`almiao/voice-notes` 的 `transcripts/YYYY/MM/`（同名 `.md` + `.json`，与本代码库 `almiao/autowork` 彻底分离）

---

## 2. 事后标注说话人 & 自动声纹入库（边用边学）

当新录音转写后出现未识别的 `Speaker 1 / Speaker 2`，让 Agent 或手动执行以下操作即可**同时回写 GitHub `.md` / `.json` 并自动截取该人物清晰语段抽取 192 维声纹向量入库**（若同名人物已在库中，自动做 L2 均值融合，越用越准）：

```bash
# 1. 从 VPS 读取 API_TOKEN（或直接使用本机保存的 Token）
TOKEN=$(ssh shanlu-vps "grep '^API_TOKEN=' /opt/shanlu/server/.env | cut -d= -f2-")

# 2. 标注说话人并自动入声纹库（<recording_id> 取自 Markdown frontmatter 的 id 字段）
curl -X POST "https://www.envready.icu:8443/api/v1/recordings/<recording_id>/label-speakers" \
  -H "Authorization: Bearer ${TOKEN}" \
  -H "Content-Type: application/json" \
  -d '{
    "mapping": {
      "Speaker 2": "张总",
      "Speaker 3": "王工"
    },
    "enroll_voiceprint": true
  }'
```

*(如果只想修正当前文件人名、不写入声纹库，将 `enroll_voiceprint` 设为 `false`。)*

### 声纹库日常管理

```bash
# 查看当前已注册声纹列表
curl -sS -H "Authorization: Bearer ${TOKEN}" \
  https://www.envready.icu:8443/api/v1/voiceprints

# 直接上传一段 10-30 秒清晰人声样本注册声纹
curl -X POST https://www.envready.icu:8443/api/v1/voiceprints \
  -H "Authorization: Bearer ${TOKEN}" \
  -F "name=某人姓名" \
  -F "file=@sample.m4a"

# 删除指定声纹
curl -X DELETE -H "Authorization: Bearer ${TOKEN}" \
  https://www.envready.icu:8443/api/v1/voiceprints/<vp_id>
```

> **声纹匹配阈值调整**：在 `/opt/shanlu/server/.env` 中配置 `VOICEPRINT_THRESHOLD`（默认 `0.50`，推荐范围 `0.48–0.60`），改完后 `systemctl restart shanlu-api` 生效。

---

## 3. 常用 VPS 运维与排查命令

```bash
# 查看服务状态与实时内存占用
ssh shanlu-vps "systemctl status shanlu-api --no-pager"

# 查看最近 80 行运行日志（含 ASR / 声纹余弦分数 / GitHub 写入状态）
ssh shanlu-vps "journalctl -u shanlu-api -n 80 --no-pager"

# 重启服务（证书自动续签或修改 .env 后执行）
ssh shanlu-vps "systemctl restart shanlu-api && sleep 2 && curl -sS https://www.envready.icu:8443/api/v1/health"

# 确认原有代理和 Python 服务完好
ssh shanlu-vps "ps aux | grep -E 'trojan-go|/root/server/server.py' | grep -v grep"
```

### 发布服务端更新到 VPS

```bash
COPYFILE_DISABLE=1 tar -czf /tmp/shanlu-server.tar.gz \
  -C server --exclude=.venv --exclude=.pytest_cache --exclude=__pycache__ \
  --exclude='*.pyc' --exclude=.env --exclude=data --exclude=uv.lock \
  pyproject.toml .env.example README.md app deploy

ssh shanlu-vps "tar -xzf - -C /opt/shanlu/server && chown -R root:root /opt/shanlu/server && systemctl restart shanlu-api" < /tmp/shanlu-server.tar.gz
```

---

## 4. 关键资源到期与安全提醒

- **域名 `envready.icu`**（NameSilo）：`2027-01-29 23:59:59 UTC`（北京时间 `2027-01-30`）到期，续费管理：https://www.namesilo.com/account_domains.php
- **VPS HostDare**（`185.186.146.253`）：创建日 `2026-01-30`，账单与续费查看：https://bill.hostdare.com/clientarea.php → `Services → My Services`
- **TLS 证书**（`www.envready.icu`）：由 `acme.sh` 自动续签至 `/etc/letsencrypt/live/www.envready.icu/`，续签后需 `systemctl restart shanlu-api` 加载新证书。
- **密钥轮换**：修改 `/opt/shanlu/server/.env` 后执行 `systemctl restart shanlu-api` 即可无缝生效。
