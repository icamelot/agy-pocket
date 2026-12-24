# AGY Pocket (`agy-pocket`)

自托管 Linux 后端 + 原生 Android（Kotlin + Jetpack Compose）客户端，通过 **Tailscale** 在手机上远程使用本机官方 `agy` CLI，提供接近 Antigravity 网页端/桌面端的完整体验，同时彻底解决切后台 / 断网 / 杀进程导致的断连丢字问题。

---

## 核心特性 (v0.2.0)

1. **电脑已有 / 运行中会话全量同步与接管**
   - 直接只读接入本机 `~/.gemini/antigravity-cli/conversation_summaries.db` 与 `transcript.jsonl`，电脑端跑过的旧会话与正在运行的会话全部可见。
   - 点开电脑端正在运行的会话可实时围观流式进展；点开空闲历史会话可直接通过 `agy --resume <id>` 在原工作目录无缝接管续聊。
   - 支持 FTS5 全文搜索、按状态筛选（全部 / 运行中 / 收藏 / 含子任务）、置顶与重命名。
2. **Project 分组、服务端目录浏览器与在线新建文件夹**
   - 左侧栏按 Project / Workspace 折叠分组，支持在指定项目下直接新建对话。
   - 内置安全的服务端目录浏览器（受 `ALLOWED_ROOTS` 白名单约束防路径穿越），支持逐级浏览并在选目录时直接**新建文件夹 (`mkdir`)**、指定运行目录 (`cwd`) 与附加挂载目录 (`--add-dir`)。
3. **完整对话与辅助面板能力（对标网页端）**
   - 后台持久运行 + SQLite（WAL）事件序号 `seq` + SSE `after_seq` 无损断线续传与自动重连。
   - 模型选择器（`agy models`）、执行模式（`auto` / `accept-edits` / `plan`）、推理强度（`--effort`）与沙箱策略（`--sandbox`）。
   - 可折叠思考过程（Thinking）与工具调用步骤卡片、`/` Slash 命令与本地 Skills 补全、`@` 工作区文件引用、图片/文件上传附件、运行中追问排队（Queue）。
   - 完整 Markdown 渲染：表格、代码块卡片（一键复制）、数学公式块、可点击链接、整条回复一键复制。
   - 辅助面板（Auxiliary Sheet）：浏览会话 **Artifacts**（Markdown/文本/图片）、查看当前工作区 **Files Changed / Git Diff**、查看派生 **Subagents**。
   - 账号额度看板（`agy usage` 5 小时/每周剩余进度条）、MCP/Skills/Plugins 环境查看、多服务器配置切换、深浅色与字体调节、任务完成通知提醒。
4. **安全与合规**
   - 以普通用户身份封装调用官方 `agy` CLI；支持仅绑定 Tailscale IP + 恒定时间静态 Bearer Token 鉴权；`allowBackup="false"` 保护本地凭据；v0.2.0 支持直接覆盖安装 v0.1.0 并完整保留已保存的后端地址与 Token。

---

## 一、Linux 后端启动方式

### 1. 配置环境变量
```bash
cd backend
cp .env.example .env

# 生成强随机 Token
python3 -c "import secrets; print(secrets.token_urlsafe(32))"
```

编辑 `backend/.env`：
```env
# 推荐只绑定本机 Tailscale IP（通过 `tailscale ip -4` 获取）
HOST=100.x.y.z
PORT=8787
AUTH_TOKEN=<上面生成的随机 Token>

# agy 执行目录与默认模式（auto | accept-edits | plan）
AGY_WORKDIR=/home/<your-user>
AGY_MODE=auto
# 可选：自定义目录浏览器允许访问的根目录白名单（冒号分隔）
# ALLOWED_ROOTS=/home/<your-user>:/data/<your-user>
```

### 2. 前台启动 / 用户级 `systemd` 常驻
```bash
cd backend && ./run.sh
```

配置用户级 `systemd` 后台常驻（免 sudo，先将 `backend/agy-mobile.service.example` 中的路径替换为实际路径）：
```bash
mkdir -p ~/.config/systemd/user
cp backend/agy-mobile.service.example ~/.config/systemd/user/agy-mobile.service
systemctl --user daemon-reload
systemctl --user enable --now agy-mobile.service
systemctl --user status agy-mobile.service
```

---

## 二、Android 客户端安装与编译

### 方式 A：直接下载 GitHub Release 中的 APK（支持覆盖升级）
从本仓库 **Releases** 页面下载最新 `agy-pocket-v0.2.0-debug.apk` 直接安装。若此前已安装 v0.1.0，可直接覆盖升级并自动保留已配置的服务器地址与 Auth Token。

### 方式 B：命令行编译（无需 Android Studio）
```bash
cd android
export ANDROID_HOME=/path/to/android-sdk
./gradlew assembleDebug testDebugUnitTest
# 产物位于: android/app/build/outputs/apk/debug/app-debug.apk
```

### 方式 C：Android Studio 打开
用 Android Studio 打开 `android/` 目录，等待 Gradle Sync（JDK 17+，SDK 35）后直接 Build APK 或 Run 到真机。
