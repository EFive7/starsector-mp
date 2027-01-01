# Starsector Multiplayer (SS-MP) v0.3.3

[简体中文](README.md) | **English**

**Real-Time Authoritative Multiplayer Mod for Starsector 0.98a-RC8**

> 📢 Also officially released on the [Starsector Chinese Forum (Fossic)](https://www.fossic.org/thread-22283-1-1.html). Feel free to share feedback in the forum thread or open a GitHub Issue.

SS-MP v0.3 uses a **Dedicated Headless Authoritative Campaign Server + Independent Player Task Forces + Concurrent Battle Workers** architecture. Every player joins the same authoritative sector hosted by `ss-server` on equal footing—nobody needs to stay online as a dedicated campaign host. Players explore, trade, and fight independently on the native Starsector campaign map, while being able to jump into teammates' ongoing battles at any time to assist or spectate.

> **Supported Version**: Vanilla **Starsector 0.98a-RC8** only. The server and all clients must run the exact same game version and mod setup (third-party ship, weapon, or major faction mods are not supported yet).

---

## What's New in v0.3.3

- **Silent periodic autosaves**: `campaign-autosave-minutes` (default 10 min) now saves to disk and refreshes the server cache silently without broadcasting `CMD_SAVE_READY` to force online clients to `quickLoad()`; hot-align notifications are reserved for real `S:`/`C:` structural/colony drift or manual `campaign save`.
- **Fixed false fleet-wiped rescue popups & credit loss**: Server continuously maintains the hidden anchor fleet (100% hull, CR ≥ 70%, replenished supplies/fuel/crew, at least 1 valid ship); client `applyCoopRoster` adds new ships before removing old ones so player fleet count never hits 0, and non-market credit-delta sync is guarded against open dialogs and empty fleets.
- **Fixed refit persistence & cargo preservation during hot-align**: `MemberCodec.rebuildVariant` (including recursive module variants) and fallback/visual ships now enforce `VariantSource.REFIT` so `campaign.xml` saves keep refits; client roster sync reconciles in-place by `memberId` + `hullId`, defers updates while Refit/Market/Dialog UI is open, includes weapon-group mode in signatures, and flushes dirty rosters while preserving non-supply/fuel/crew cargo (weapons, fighters, commodities, special items) across `quickLoad()`.
- **Stopped tutorial popups resetting on sync**: Server disables `CampaignHelpManager`, marks all 23 built-in help keys as `doNotShow` and `shownWelcome = true`, and persists the normalized save on load so cargo/low-CR help prompts stop reappearing.

---

## What's New in v0.3.2

- **Fixed campaign fleet refits, ship add/remove, and officer sync not persisting to the server**:
  - Added `MemberCodec.validateSingleTeamRosterBundle` so `HeadlessCampaignHost.onCoopRoster` no longer rejects player-only (`teamId == 0`) roster packets with the two-sided combat validator (and logs any rejection reason instead of dropping silently);
  - Synced officer (`captain`) and `personalityOverride` changes on existing ships, fixing the vanilla `Person.isDefault()` portrait trap that blocked registering and clearing rebuilt officers;
  - Expanded recursive fleet signature tracking (`suppressedMods`, `sModdedBuiltIns`, multi-module `moduleSlots`, mothballed state, officer skills/personality), flushed dirty rosters on market close and before engaging, and shortened the post-battle roster suppression window.

---

## What's New in v0.3.1

- **Windows GUI Host Helper (`SS-MP开服助手.bat`)**: Zero-CLI Chinese Windows WinForms launcher (`server-gui.ps1`) with Starsector folder auto-detection/picker, one-click save import from local `Starsector\saves\`, full visual `server.properties` editing, auto TLS fingerprint detection + one-click `IP:Port#Fingerprint` copy, graceful save-and-stop handling, and quick live management buttons.
- **Official Linux Headless Server Support**: Added `ss-server/start-server.sh` (auto-wrapping with `xvfb-run`), cross-platform path/JDK handling, `SIGTERM`/`SIGINT` graceful save-on-exit hook, and standalone `Server-Linux` archive.
- **Hot-Toggleable Attack-Neutral Switch**: Added `campaign-allow-attack-neutral` (`true` by default) and live console toggle `campaign attack-neutral [on|off]`, syncing a two-step forced-engage confirmation dialog across connected clients.
- **Solo-Player Engage Fix & Console Polish**: Fixed an issue where engaging as the sole online player prematurely triggered `resetBattle()` when switching from campaign to battle connection; echoed `TLS SHA-256` inside the `READY!` banner and `status` output; stripped leading UTF-8 BOM from stdin console commands.

---

## Key Features (v0.3 Series)

- **Dedicated Headless Authoritative Campaign Server (`ss-server`)**
  - Runs the real Starsector campaign engine headlessly (`HeadlessCampaignEngine`) via custom LWJGL shims, authoritatively driving campaign time, AI fleets, markets, diplomacy, battle resolution, and world saves—no player host required.
  - Supports up to `8` players by default (`max-players` configurable up to `127`), startup save loading (`campaign-save=`), runtime console save switching (`campaign load <dir>`), periodic autosaves, and clean shutdown saving.
- **Independent Player Task Forces & Persistence**
  - Each player spawns and controls their own real task force (`ssmp_taskforce`) in the authoritative sector; ships, refits, crew/supplies/fuel, and cargo are persistently tracked per player by the server.
  - Clients run on the genuine Starsector campaign map, retaining 100% native navigation, jump-points, hyperspace slipstreams, market trading, and `R` refit controls.
- **Concurrent Multi-Battle Workers & Single-Port TLS Proxy**
  - Built-in Battle Worker process pool (`campaign-max-battle-workers=2`, `768MB` per worker by default) lets multiple players fight separate real-time battles across different star systems simultaneously without freezing or blocking one another.
  - All battle workers bind only to localhost and are transparently proxied by `ss-server` over the primary port (default TCP `25565`), so you only need to forward or allow **one** TCP port.
- **Zero-Interruption Engagements & In-Combat Map Visibility**
  - When any player enters combat, other players' campaign maps are never paused, frozen, or blocked by forced modal popups; they receive a subtle bottom-left notice and can press `F7` anytime to join or spectate any active concurrent battle.
  - Engaged ally task forces and enemy fleets remain visibly marked with `[交战中]` (In Combat) across the campaign map.
- **Native Map Sync & Automatic World-Drift Hot-Align**
  - Real-time synchronization of NPC fleets, allied task forces, sector calendar, market commodity stocks/prices, and faction relations.
  - Four-segment world fingerprint (`S|R|C|E`) continuously checks sector structure (`S`), relations (`R`), colonies (`C`), and economy (`E`). When structural/colony drift (`S:`/`C:`) occurs while battles are idle, the server auto-saves and broadcasts `CMD_SAVE_READY`; with background save-sync and default `autoHotAlign=true`, clients silently download the updated save into slot `save_ssmp_coop` (without touching personal saves) and automatically `quickLoad()` + reconnect after 3 seconds of idle time (toggleable to prompt mode in `F7` / `F10`).
- **Independent / Shared Wallets & Recovery Tools**
  - Defaults to independent player wallets (`campaign-shared-wallet=false`, `50,000 C` starting credits), with `/pay <player> <amount>` supporting online and offline transfers; optional `campaign-shared-wallet=true` enables a shared team pool.
  - Players wiped out or down to a single ship can use `/respawn` (5-minute cooldown) to rebuild an emergency survival fleet at a safe staging point.
- **Global Authoritative Bounty Board & Gate Discovery Sync**
  - View, accept, and drop shared server-wide bounties via `F7` or `/bounty`, tracking target system, coordinates, fleet size, and payout; the killer receives 100% bounty credits and assisting teammates earn a `+25%` bonus.
  - Gate scanning is synchronized server-wide by default (one player scans, everyone shares access), with an optional `campaign-unlock-all-gates=true` setting or `campaign unlock-gates` console command.
- **Full In-Game Configuration & Secure Transport**
  - Built-in `F10` (main menu) and `F7` (campaign) configuration panels with `IP:Port#Fingerprint` one-click clipboard paste, plus `F6` global chat, battle feed, tactical quick-phrases, and slash commands.
  - End-to-end **TLSv1.3** encryption with 64-char SHA-256 certificate pinning and optional `access-token` room password.
  - Includes the 3-ship PVP test mission (`Missions -> 联机舰队对战 · 三舰部署`) for quick connection and combat verification.

---

## Repository Structure

```text
starsector-mp/
├── common/             Shared network protocol, combat codecs & messages (ssmp.protocol / ssmp.combat)
├── ss-server/          Dedicated headless authoritative server, campaign host & battle worker manager
├── client-mod/         Starsector client mod (F10/F7/F6 UI, campaign sync & combat takeover)
├── sync-tool/          Out-of-sandbox save sync CLI & silent background auto-sync daemon
├── tools/              Headless LWJGL shim generator, zero-comment checker & test profile scripts
├── tests/              Protocol, sandbox campaign & concurrent battle integration tests
├── build.ps1           One-command build & packaging script for client, server & sync-tool
└── launch-mp-test.bat  One-click local multi-client + headless server test launcher
```

---

## Quick Start

Download the release archives from [Releases](../../releases) (`Client`, `Server`, `Server-Linux`, or `Full`):

### 1. Server Setup (`ss-server`)
- **Windows (Recommended GUI Host Helper)**:
  1. Extract `ss-server` into a standalone directory (**do not** place it inside your Starsector installation root).
  2. Double-click `ss-server\SS-MP开服助手.bat`, select your Starsector directory, click the save-import button to copy a vanilla `0.98a-RC8` save, adjust settings, and click Start.
  3. Forward/allow **only one** TCP port (`25565` by default) and click the one-click copy button (`IP:Port#Fingerprint`) to share with friends for `F10` paste (or run `start-server.bat "C:\Path\To\Starsector"` in CLI).
- **Linux Headless Cloud Server**:
  1. Install `xvfb` (`sudo apt-get install -y xvfb`), extract Starsector Linux and `ss-server` into separate directories, and run `chmod +x start-server.sh`.
  2. Place your vanilla save in `saves/`, edit `server.properties`, allow TCP `25565`, and launch `./start-server.sh /opt/starsector` (recommended under `tmux` or `systemd`).

### 2. Client Installation & Joining (`ss-mp-client`)
1. Copy `ss-mp-client` to `Starsector\mods\ss-mp-client\` and enable `Starsector Multiplayer Client (SS-MP)` (`0.3.3`) in the launcher.
2. **Recommended**: Launch the game by double-clicking `Starsector\mods\ss-mp-client\start-coop-client.bat` (starts the background save-sync daemon silently and exits automatically with the game).
3. In the main menu, press `F10` (or click the bottom-left button) to set a unique player name and paste the host's `IP:Port#Fingerprint` string (or enter host/port/fingerprint manually) plus access token, then save.
4. Load into any campaign map, press `F7` -> pull the latest shared server save (stored safely in `save_ssmp_coop`), load that save, then press `F7` -> join the v0.3 dedicated headless server to spawn your task force.

---

## Controls & Commands Reference

### Hotkeys
- `F10`: Main-menu multiplayer configuration panel
- `F7`: In-campaign multiplayer console (join / sync save / bounty board / join active battles / hot-align mode / settings)
- `F6`: Global chat, battle log & tactical quick-phrases (supports slash commands)
- `F1 ~ F8`: Switch piloted ship in combat | `U`: Toggle server AI takeover | `Tab`: Tactical order sync | `F9`: Reset PVP match

### Chat Slash Commands (`F6`)
- `/help`: List available commands
- `/bounty` | `/bounty accept <id>` | `/bounty drop <id>`: View, accept, or drop shared server bounties
- `/who`: List online players, locations, ship counts & credits
- `/battles`: List active concurrent encounters & worker assignments
- `/pay <player> <amount>`: Transfer credits (independent wallet mode, works offline)
- `/respawn`: Rebuild an emergency survival fleet when wiped or down to 1 ship (5-min cooldown)

### Server Console Commands
- `help` | `status` | `players` | `say <message>` | `stop`
- `campaign load <dir>` | `campaign save [dir]` | `campaign status` | `campaign players`
- `campaign battles` | `campaign bounties [refresh]` | `campaign credits <player> <amount|+delta|-delta>`
- `campaign respawn <player>` | `campaign gates` | `campaign unlock-gates` | `campaign attack-neutral [on|off]` | `campaign pause` / `resume`

---

## Building from Source

### Prerequisites
- **JDK 17** (`javac`, `jar`)
- **Python 3** (headless LWJGL shim generation & source check)
- A local copy of vanilla **Starsector 0.98a-RC8** (referenced at compile time; no copyrighted Starsector assets are distributed in this repository)

### Build Command
Run from the repository root in PowerShell:

```powershell
powershell -ExecutionPolicy Bypass -File ".\build.ps1" -StarsectorDir "D:\Games\Starsector" -Package
```

Outputs are generated in `dist\ss-mp-client\`, `dist\ss-server\`, `dist\ss-mp-client.zip`, and `dist\ss-server.zip`.

Verify the zero-comment source rule after edits:

```bash
python tools/check_no_comments.py
```

---

## License & Disclaimer

- Licensed under the **MIT License** — see [LICENSE](LICENSE).
- This is an unofficial third-party multiplayer modification and is not affiliated with or endorsed by Fractal Softworks. No Starsector game files, sprites, audio, or data assets are included in this repository.
