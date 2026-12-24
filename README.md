# AGY Pocket (`agy-pocket`)

自托管 Linux 后端 + 原生 Android（Kotlin + Jetpack Compose）客户端，通过 **Tailscale** 在手机上远程使用本机官方 `agy` CLI，交互体验对标 ChatGPT 手机端，彻底解决切后台 / 断网 / 杀进程导致的断连丢字问题。

---

## 核心特性

1. **后台持久运行与无损状态恢复**
   - 后端将每次对话执行封装为与 HTTP 生命周期完全解耦的 `asyncio` 后台任务，调用官方 `agy -p --output-format stream-json [--resume <conversation_id>]`。
   - 所有会话、消息、运行状态与递增序号事件（`run_events.seq`）实时落盘 SQLite（WAL 模式）。
   - 手机切后台、切换 Wi-Fi/5G 或被系统杀进程后，重新打开 App 自动拉取最新快照并从 `after_seq` 续接 SSE 流式输出，不丢字、不重复。
2. **原生移动端体验**
   - Jetpack Compose Material 3（自适应深色/浅色模式），支持左侧抽屉切换/新建/删除会话。
   - 支持流式 Markdown 与代码块卡片渲染（显示语言标识 + 一键复制）、流式光标、中断生成按钮与软键盘顺滑顶起适配（`enableEdgeToEdge` + `imePadding`）。
   - 设置页支持自定义后端地址（`http://<Tailscale-IP>:8787`）与 Auth Token，内置“测试连接”校验网络与鉴权。
3. **安全与合规**
   - 不逆向任何网页版私有接口，以普通用户身份调用官方 `agy` CLI。
   - 支持只绑定 Tailscale 网卡 IP（`HOST=100.x.y.z`），所有 `/api/*` 接口强制恒定时间比对静态 `Authorization: Bearer <TOKEN>`。

---

## 目录结构

```text
agy-pocket/
├── backend/
│   ├── pyproject.toml              # FastAPI / Uvicorn / aiosqlite / pytest 依赖
│   ├── .env.example                # 监听地址、Token、agy 参数模板
│   ├── run.sh                      # 一键启动脚本
│   ├── agy-mobile.service.example  # 用户级 systemd 常驻服务模板
│   ├── app/
│   │   ├── config.py               # 环境变量配置加载
│   │   ├── db.py                   # SQLite Schema、事务落盘与孤儿任务恢复
│   │   ├── agy_runner.py           # agy CLI 命令拼装与 stream-json 解析
│   │   ├── run_manager.py          # 后台子进程托管、SSE 回放与广播、取消
│   │   ├── routes.py               # REST + SSE 路由与 Bearer 鉴权
│   │   └── main.py                 # FastAPI 入口与生命周期管理
│   └── tests/
│       ├── test_api_and_recovery.py # 单元与断线续传/取消/重启恢复测试
│       └── smoke_live_agy.py        # 真实本机 agy 两轮 --resume 端到端冒烟测试
├── android/
│   ├── settings.gradle.kts
│   ├── build.gradle.kts
│   ├── gradle.properties
│   └── app/
│       ├── build.gradle.kts
│       └── src/main/
│           ├── AndroidManifest.xml
│           ├── res/xml/network_security_config.xml
│           └── java/com/agymobile/app/
│               ├── MainActivity.kt
│               ├── data/{SettingsStore,ApiModels,AgyApiClient}.kt
│               └── ui/{ChatViewModel,ChatScreen,SettingsScreen,MarkdownParser,MarkdownText}.kt
└── docs/superpowers/specs/2026-12-23-agy-mobile-mvp-design.md
```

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
```

### 2. 前台启动验证
```bash
cd backend
./run.sh
```

验证健康检查与鉴权：
```bash
curl http://127.0.0.1:8787/healthz
curl -H "Authorization: Bearer <你的TOKEN>" http://127.0.0.1:8787/api/ping
```

### 3. 配置用户级 `systemd` 后台常驻（免 sudo）
先根据本机实际路径修改 `backend/agy-mobile.service.example` 中的 `<YOUR_USER>` 与 `<PATH_TO_REPO>`，再执行：
```bash
mkdir -p ~/.config/systemd/user
cp backend/agy-mobile.service.example ~/.config/systemd/user/agy-mobile.service
systemctl --user daemon-reload
systemctl --user enable --now agy-mobile.service
systemctl --user status agy-mobile.service
# 查看日志：
journalctl --user -u agy-mobile.service -f
```

---

## 二、Android 客户端打包与安装

### 方式 A：直接下载 GitHub Release 中的 APK
从本仓库 **Releases** 页面下载 `app-debug.apk` 到手机安装，或在开启 USB 调试后执行：
```bash
adb install -r app-debug.apk
```

### 方式 B：命令行编译（无需 Android Studio）
```bash
cd android
export ANDROID_HOME=/path/to/android-sdk
./gradlew assembleDebug testDebugUnitTest
# 产物位于: android/app/build/outputs/apk/debug/app-debug.apk
```

### 方式 C：在 Android Studio 中打开打包
1. 在 Android Studio 中选择 **Open** 打开 `android/` 目录。
2. 等待 Gradle Sync 完成（需要 JDK 17+，SDK 35）。
3. 点击 **Build → Build Bundle(s) / APK(s) → Build APK(s)** 或直接点 **Run** 安装到真机。

---

## 三、手机端首次配置
1. 确保手机与 Linux 服务器均已登录同一个 Tailscale 网络。
2. 打开 **AGY Mobile**，在设置页填写：
   - **后端地址**：`http://<Linux的Tailscale IP>:8787`
   - **Auth Token**：与 `backend/.env` 中 `AUTH_TOKEN` 一致
3. 点击 **测试连接** 确认绿色连通，点击 **保存并进入** 即可开始对话。
