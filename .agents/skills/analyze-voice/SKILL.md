---
name: analyze-voice
description: 一键拉取最新「闪录」语音逐字稿，自动找出尚未分析的新录音，用深度工作顾问视角生成结构化纪要、隐性问题与风险诊断、待办清单及实战建议，写入 notes/ 并自动推送回 GitHub。
---

# 一键分析新增语音逐字稿 (`/analyze-voice`)

当你被调用时，按以下步骤全自动完成新增录音的增量分析与沉淀：

## 执行步骤

1. **同步最新逐字稿**
   - 在当前仓库根目录执行 `git pull --rebase origin main`，拉取 VPS 刚提交的 `transcripts/` 文件。

2. **扫描未分析的录音（增量）**
   - 遍历 `transcripts/` 下所有 `*.md` 文件（排除 `transcripts/README.md`）。
   - 对每个 `transcripts/YYYY/MM/<basename>.md`，检查对应的 `notes/YYYY/MM/<basename>.md` 是否已存在。
   - 若用户指定了某条录音 ID 或文件名，则只分析（或重跑）那一条；否则仅处理尚未生成 `notes/` 的新增录音。
   - 如果没有新增录音，直接简洁告知用户“当前暂无未分析的新录音”并结束。

3. **深度分析并写入 `notes/YYYY/MM/<basename>.md`**
   - 优先读取对应的 `transcripts/YYYY/MM/<basename>.md`（必要时结合同名 `.json` 核对精确时间戳与说话人）。
   - 结合本仓库已有 `notes/` 或 `insights/` 的近期上下文（若有相关项目/人物延续），严格避免空洞鸡汤与车轱辘话，直击要害，按以下格式写出 `notes/YYYY/MM/<basename>.md`：

```markdown
---
id: <与原逐字稿一致的 recording_id>
title: "<简洁精准的事件标题>"
recorded_at: <原 recorded_at>
duration_sec: <原 duration_sec>
source_transcript: "transcripts/YYYY/MM/<basename>.md"
tags:
  - <自动提炼 2-4 个主题标签>
analyzed_at: <当前本地 ISO 时间>
---

# <事件标题>

## 一、核心摘要
- （3–5 条高密度事实结论，说清背景、核心议题与最终结论）

## 二、暴露的问题与隐性风险
- （跳出字面，指出对话中隐含的口径分歧、资源卡点、模糊承诺、逻辑漏洞或推进阻力；如为纯个人自言自语/闪念，则提炼想法盲点与待验证假设）

## 三、明确待办（Action Items）
- [ ] **[负责人]** 具体行动项（时间节点 / 验收标准）

## 四、给「我」的实战建议
1. （直接、可执行、不打官腔的具体建议或下一步沟通切入点）
2. ...

## 五、关键原话锚点
- `[HH:MM:SS] 说话人`：关键原话摘录（便于回溯）
```

4. **提交并推送到 GitHub**
   - 执行 `git add notes/ && git commit -m "docs(notes): analyze <数量> new voice transcript(s)" && git push origin main`。

5. **向用户汇报精华**
   - 在对话中用极简篇幅汇报本次分析了哪几条录音，列出每条最关键的 **1 条风险/洞察 + 待办清单**，并附上可点击的 `file://` 文件链接。
