# Starsector Multiplayer (SS-MP) v0.3

**简体中文** | [English](README_EN.md)

**《远行星号》Starsector 0.98a-RC8 实时权威多人联机 Mod**

> 📢 本 Mod 已同步发布于 [远行星号中文论坛（Fossic）](https://www.fossic.org/thread-22283-1-1.html)，欢迎前往论坛主贴交流反馈或通过 GitHub Issues 提交问题。

SS-MP v0.3 采用「**专用无头权威战役服 + 独立特遣队 + 并发多战场 Worker**」架构。所有玩家以平等身份接入由 `ss-server` 权威托管的同一个真引擎星域，无需任何玩家挂机充当房主；大家可在原生大地图上各自自由探索、贸易与接战，同时随时切入队友战局驰援或观战。

> **适用版本**：仅支持纯原版 **Starsector 0.98a-RC8**。服务端与所有客户端的游戏本体及 Mod 须保持一致（当前暂勿混装第三方船包、武器包或大型势力 Mod）。

---

## 核心特性（v0.3.0）

- **专用无头权威战役服（Dedicated Headless Server）**
  - `ss-server` 通过定制无头 LWJGL 垫片直接运行真实 Starsector 战役引擎（`HeadlessCampaignEngine`），统一托管星历推进、AI 舰队、市场经济、外交变化、战斗结算与存盘。
  - 默认支持最多 `8` 人联机（`max-players` 最高可设 `127`），支持启动自动加载存档（`campaign-save=`）、控制台热切换存档（`campaign load <目录>`）、定时自动存盘与停服安全存盘。
- **多人独立特遣队与状态持久化**
  - 每位玩家接入后在权威星域生成各自独立的真实特遣队（`ssmp_taskforce`），舰船编成、武器改装、船员/补给/燃料与货舱均按玩家身份持久化保存。
  - 客户端运行在真实原版星域中，保留 100% 原版航行、跃迁、超空间滑流、市场交易与按 `R` 改装手感。
- **并发多战场 Worker 分服 & 单端口透明代理**
  - 服务端内置战斗 Worker 进程池（默认 `campaign-max-battle-workers=2`、单 Worker `768MB` 可调），支持多名玩家在不同星系同时发起彼此独立的战斗而不阻塞彼此。
  - 所有战斗 Worker 仅监听本机回环地址，由 `ss-server` 主端口（默认 TCP `25565`）通过同一条 TLS 连接透明代理，防火墙与内网穿透全程只需放行单个端口。
- **零打扰接战 & 实时战场可见性**
  - 任一玩家开战时，其他玩家大地图不暂停、不冻结、不弹强制遮挡窗，左下角仅显示战局提醒；随时按 `F7` 即可从并行战局列表切入驰援或观战。
  - 战斗期间服务端持续在大地图广播 `[交战中]` 友军特遣队与敌方舰队状态。
- **原生大地图同步 & 全自动星域热对齐**
  - 实时同步 NPC 舰队、友军特遣队、星历时间、市场商品库存/价格及派系外交关系。
  - 内置四段世界指纹（`S|R|C|E`）比对星域结构（`S`）、派系关系（`R`）、殖民地建筑（`C`）与市场库存（`E`）。当发生 `S:`/`C:` 变更且战局空闲时，服务端自动存盘推送，客户端后台同步守护静默拉取至独立槽位 `save_ssmp_coop`，并在空闲 `3` 秒后自动快速热对齐重连（可在 `F7` / `F10` 切换自动或弹窗引导）。
- **独立 / 共享钱包与求生工具**
  - 默认启用独立钱包（`campaign-shared-wallet=false`，初始 `50,000 C`），支持 `/pay <昵称> <金额>` 在线/离线转账；也可设为共享星币池。
  - 全军覆没或仅剩单舰时，可用 `/respawn`（5 分钟冷却）在安全集结点重建应急求生特遣队。
- **全服权威悬赏板 & 星门探索同步**
  - 通过 `F7`「服务端全服悬赏板」或 `/bounty` 查看、接取、放弃全服共享悬赏；击毁目标获全额赏金，协战队友额外 `+25%` 奖励。
  - 星门默认全服探索同步（任一人扫描后全员互通），亦支持 `campaign-unlock-all-gates=true` 或控制台 `campaign unlock-gates` 全解锁。
- **全中文游戏内配置 & 安全连接**
  - 主菜单 `F10` 与战役内 `F7` 均提供全中文配置面板，支持 `IP:端口#指纹` 一键粘贴；`F6` 打开全服聊天、战报记录与斜杠指令。
  - 全链路启用 TLSv1.3 + 64 位 SHA-256 证书指纹固定 + 可选 `access-token` 房间口令。
  - 保留主菜单任务「联机舰队对战 · 三舰部署」用于双人 PVP 快速演练与连通性测试。

---

## 仓库目录结构

```text
starsector-mp/
├── common/             共享协议、战斗编解码与网络消息定义 (ssmp.protocol / ssmp.combat)
├── ss-server/          专用无头权威服务端、战役托管宿主与并发战斗 Worker 管理
├── client-mod/         Starsector 客户端 Mod (F10/F7/F6 UI、本地大地图同步与战斗接管)
├── sync-tool/          沙盒外共享战役存档自动同步 CLI 与后台静默守护工具
├── tools/              无头 LWJGL 垫片生成脚本、0 注释校验脚本与测试环境准备脚本
├── tests/              联机协议、沙盒战役与并发战斗端到端测试套件
├── build.ps1           一键生成垫片、编译并打包客户端与服务端产物脚本
└── launch-mp-test.bat  单机一键双开客户端 + 无头服务端测试启动器
```

---

## 快速安装与联机使用

前往 [Releases](../../releases) 下载对应压缩包（包含客户端版、服务端版与完整整合包）：

### 1. 开服端部署（`ss-server`）
1. 将 `ss-server` 解压到独立目录（请勿直接放入 Starsector 游戏根目录内）。
2. 复制一份纯原版 `0.98a-RC8` 战役存档至服务端 `saves\` 目录，并在 `ss-server\server.properties` 中设置 `campaign-save=存档目录名`（也可留空，启动后在控制台执行 `campaign load <目录>`）。
3. 运行 `start-server.bat "你的Starsector路径"`。
4. 在防火墙或内网穿透中仅放行单个 TCP `25565` 端口，并将控制台打印的 64 位 `serverCertificateSha256` 证书指纹发给所有联机玩家。

### 2. 客户端安装与进服（`ss-mp-client`）
1. 将 `ss-mp-client` 复制到 `Starsector\mods\ss-mp-client\`，在游戏启动器中勾选启用 `Starsector Multiplayer Client (SS-MP)`（`0.3.0`）。
2. **推荐**直接双击 `Starsector\mods\ss-mp-client\start-coop-client.bat` 启动游戏（会在后台静默拉起存档同步守护进程，随游戏退出自动关闭）。
3. 主菜单按 `F10`（或点击左下角入口），填写**互不重名**的玩家昵称、服务器地址、端口、64 位 TLS 指纹（本机 `127.0.0.1` 可留空）与房间口令并保存。
4. 进入任意本地存档大地图后按 `F7` -> 选择「一键拉取服务端最新共享存档」，自动写入独立槽位 `save_ssmp_coop` 并打开读档界面；读取该共享存档后再次按 `F7` -> 选择「接入 v0.3 专用无头服务端联机」即可生成独立特遣队。

---

## 快捷键与常用指令速查

### 游戏内快捷键
- `F10`：主菜单联机配置面板
- `F7`：战役联机控制台（接入联机 / 拉取存档 / 全服悬赏板 / 切入并行战局 / 热对齐策略 / 修改配置）
- `F6`：全服聊天、战报记录与 6 条快捷战术短语（支持斜杠指令）
- `F1 ~ F8`：战斗中切换当前控制的己方舰船 | `U`：切换服务端 AI 托管 | `Tab`：战术指令同步 | `F9`：PVP 重置战局

### F6 聊天斜杠指令
- `/help`：查看指令帮助
- `/bounty` | `/bounty accept <id>` | `/bounty drop <id>`：查看、接取或放弃全服悬赏
- `/who`：查看在线玩家位置、舰数与星币
- `/battles`：查看当前并发战局与 Worker 分布
- `/pay <昵称> <金额>`：玩家间转账（独立钱包模式可用，支持离线收款）
- `/respawn`：全灭或仅剩单舰时重建应急求生特遣队（5 分钟冷却）

### 服务端控制台常用命令
- `help` | `status` | `players` | `say <消息>` | `stop`
- `campaign load <目录>` | `campaign save [目录]` | `campaign status` | `campaign players`
- `campaign battles` | `campaign bounties [refresh]` | `campaign credits <昵称> <数值|+增|-减>`
- `campaign respawn <昵称>` | `campaign gates` | `campaign unlock-gates` | `campaign pause` / `resume`

---

## 从源码编译构建

### 环境依赖
- **JDK 17**（`javac`、`jar`）
- **Python 3**（用于生成无头 LWJGL 垫片及源码校验）
- **Starsector 0.98a-RC8** 本地安装目录（编译时引用核心 `.jar` 并从 `lwjgl.jar` 反射提取签名生成垫片，不会在仓库中分发游戏本体文件）

### 编译与打包命令
在项目根目录运行 PowerShell：

```powershell
powershell -ExecutionPolicy Bypass -File ".\build.ps1" -StarsectorDir "D:\Games\Starsector" -Package
```

构建完成后，产物将输出至 `dist\ss-mp-client\`、`dist\ss-server\`，以及 `dist\ss-mp-client.zip`、`dist\ss-server.zip`。

本仓库保持源码零注释规范，修改代码后可运行校验：

```bash
python tools/check_no_comments.py
```

---

## 开源协议与免责声明

- 本项目基于 **MIT License** 开源，详见 [LICENSE](LICENSE)。
- 本项目为非官方第三方联机 Mod，与 Starsector 开发商 Fractal Softworks 无任何隶属或授权关系；本仓库不包含任何 Starsector 游戏本体程序、贴图、音频或数据文件，玩家与服主须自行拥有正版游戏本体环境。
