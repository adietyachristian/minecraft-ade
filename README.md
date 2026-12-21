<p align="center">
  <img src="docs/icon.png" alt="MCADE command-block terminal icon" width="96" height="96" />
</p>

<h1 align="center">Minecraft ADE (MCADE)</h1>

<p align="center">
  <strong>A pure Minecraft Agentic Development Environment (ADE): run AI coding agents (Claude Code, Codex, shell) and live VT100/ANSI terminals inside official Minecraft 26.3 — with 3D wall monitors, voxel agent avatars, HUD tracking, and zero server mods.</strong>
</p>

<p align="center">
  <a href="https://github.com/adietyachristian/minecraft-ade/releases/latest"><img src="https://img.shields.io/github/v/release/adietyachristian/minecraft-ade?style=flat-square&color=5FE0EE" alt="Latest Release" /></a>
  <img src="https://img.shields.io/badge/Minecraft-26.3-6EF088?style=flat-square" alt="Minecraft 26.3" />
  <img src="https://img.shields.io/badge/Fabric-0.20.1%2B-F2CC60?style=flat-square" alt="Fabric Loader 0.20.1+" />
  <img src="https://img.shields.io/badge/Java-25-FF8890?style=flat-square" alt="Java 25" />
  <img src="https://img.shields.io/badge/Environment-Client--Side%20Only-D2A8FF?style=flat-square" alt="Client-Side Only" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-blue?style=flat-square" alt="MIT License" /></a>
</p>

---

## What is Minecraft ADE?

**Minecraft ADE** (`MCADE` / mod ID `mcade`) is an open-source, **100% client-side Fabric mod for official Minecraft 26.3** that turns Minecraft into an **Agentic Development Environment (ADE)**. It connects to your local [`herdr-core` (`hc`)](https://herdr.dev) runtime so you can monitor, spawn, send commands to, and attach live interactive terminal sessions — including **Claude Code**, **Codex**, **vim**, and your system shell — directly from the Minecraft title screen, singleplayer worlds, or vanilla multiplayer servers.

Unlike in-game scripting mods such as ComputerCraft / CC:Tweaked, MCADE connects to **real persistent OS terminals** running outside the game JVM, so your AI coding agents keep running even if you close Minecraft, and your sessions stay synced with the native Herdr desktop app.

### Quick Facts

| Attribute | Details |
| :--- | :--- |
| **Mod ID** | `mcade` |
| **Minecraft Version** | `26.3` (unobfuscated) |
| **Mod Loader** | Fabric Loader `>=0.19.3` (tested on `0.20.1`) |
| **Required Dependency** | Fabric API (`0.169.4+26.3` or newer for `26.3`) |
| **Terminal Runtime** | [`herdr-core` (`hc`)](https://herdr.dev) running locally |
| **Java Version** | Java `25` |
| **Environment** | Client-side only (no server mod required, safe on vanilla multiplayer) |
| **Mixins** | **Zero mixins** (minimal conflict risk with Litematica, MiniHUD, Tweakeroo, MaLiLib, etc.) |
| **License** | MIT (`mcade` code) · SIL OFL 1.1 (bundled `JetBrains Mono Regular`) |
| **Platforms** | macOS (Apple Silicon & Intel), Linux, Windows *(shell wrapper auto-detected)* |

---

## Key Features

- **Live VT100 / ANSI / Truecolor Terminal Inside Minecraft** — Full custom `TerminalEmulator` supporting 16/256/24-bit RGB colors, primary and alternate screen buffers (for `claude`, `codex`, `vim`, `htop`, `less`), 1,000-line scrollback, DECSTBM scrolling regions, DSR/DA auto-replies, OSC window titles, incremental UTF-8 decoding (box-drawing characters `─│╭╮╰╯` and spinners render cleanly), and bracketed paste.
- **Pure Minecraft Inventory-Style ADE Screen (`F8`)** — Obsidian/deepslate beveled UI with a **Spaces & Agents sidebar** (resolved space names, live `status.msg`, `ERROR` state, `WORKING` elapsed timers, sub-agent tree grouping, `Show settled` toggle, and `Recent` workspaces), top **Space → Tab Bar** with `+`, 2-pane horizontal **Split Pane** (`Cmd+D`), top action toolbar (`R`, `+New`, `Split`, `Copy`, `Paste`, `^C`, `Kill`, `X`), bundled **`JetBrains Mono`** monospace font (`mcade:terminal`), blinking block cursor, and a **Minecraft Hotbar (slots `1–9`)** with clickable `!N` urgent jump pill.
- **Full Terminal Interaction** — SGR mouse mode forwarding (`?1000/?1002/?1003/?1006`) for TUI apps (`vim`, `htop`, Claude Code), `Shift`-drag or normal drag-to-select text copying (`Cmd+C`), `↓ Bottom` scrollback jump badge, and `herdr.seen` turn sync so `DONE` vs `IDLE` matches the native Herdr desktop app.
- **3D Live Terminal Monitors in Your Base (`/hc pin`)** — Pin real, live-updating terminal screens onto any wall or block face (or floating in mid-air). Background `observe` streams keep multiple monitors updated simultaneously without interfering with your active `AdeScreen`.
- **3D Voxel Agent Avatars (`/hc npc`)** — Spawn client-side blocky agent robots at your base with swaying arms, coder headphones, glowing status visors, spinning status cubes, ground pedestal rings, and floating 3D nametags reflecting live states: `WORKING` (cyan), `BLOCKED` (redstone pink/red), `DONE` (emerald green), and `IDLE` (muted gray).
- **3D Raycast Targeting (`F10`)** — Look at any pinned 3D monitor or voxel agent within 12 blocks to highlight it in gold and display a crosshair prompt (`[F10] Monitor/Agent <name> · <STATUS>`). Press `F10` to jump straight into its terminal — zero conflict with right-clicking chests, doors, or blocks in multiplayer.
- **Per-Server & Per-World Anchor Persistence** — All 3D monitors and NPCs save locally in `.minecraft/config/mcade-anchors.json`, keyed automatically by server address or world name and dimension (`mp:<ip>|<dim>` / `sp:<world>|<dim>`).
- **Compact In-Game Corner HUD (`F9`)** — Keep an eye on agent counts and top live sessions while playing survival, building schematics, or exploring multiplayer.
- **Advancement-Style Toasts & Minecraft Sound FX** — Get instant top-right toast alerts when an agent transitions to `BLOCKED` (`NOTE_BLOCK_BELL`), `ERROR` (lower-pitch bell), or `DONE` (`EXPERIENCE_ORB_PICKUP`).
- **Clickable `/hc` Chat Commands** — List, spawn, send input, read logs, pin 3D monitors, spawn voxel NPCs, and open any terminal directly from Minecraft chat.
- **True Terminal Keyboard Forwarding** — Uses Minecraft 26.3's USB HID / SDL3 scancodes (`InputConstants`) so `Esc`, `Ctrl+C`, `Ctrl+D`, `Tab`, `Shift+Tab`, `Alt+<key>`, arrow keys (including DECCKM application cursor mode), and paste work accurately inside `vim` and Claude Code.

---

## How MCADE Works

```mermaid
flowchart LR
    MC["Minecraft 26.3 Client<br/>(Title Screen / Singleplayer / Multiplayer)"]
    subgraph Mod["MCADE Fabric Mod (100% Client-Side)"]
        UI["AdeScreen · AdeHud · AdeToast<br/>/hc Commands · F8/F9/F10"]
        W3D["AdeWorldRenderer<br/>3D Monitors & Voxel NPCs"]
        VT["VT100/ANSI Cell Grid<br/>+ SDL3 KeyEncoder"]
        HC_CLI["HcFramedClient & HcManager<br/>(Unix Socket / hc connect)"]
    end
    HC["herdr-core (hc)<br/>Persistent Background Runtime"]
    Agents["Claude Code · Codex · zsh / bash / PowerShell"]
    Herdr["Herdr Desktop App (optional)"]

    MC --> UI
    MC --> W3D
    UI <--> VT
    W3D <--> VT
    VT <--> HC_CLI
    HC_CLI <-->|"OpenRPC JSON-RPC + Framed Binary Streams"| HC
    HC --> Agents
    Herdr -.->|"Shares the exact same sessions"| HC
```

MCADE talks to `herdr-core` over its direct local Unix domain socket (`~/.local/state/herdr-core/default/default.sock`, falling back to `herdr-core connect`). After switching to framed mode (`hello {framed: true}`), every stream uses `herdr-core`'s binary framing (`[channel u32 LE][kind u8][len u32 LE][payload]`) with automatic `CREDIT` flow control and race-free stream registration on `terminal.attach`.

---

## Requirements

1. **Minecraft `26.3`** (with **Java 25**)
2. **Fabric Loader** `>=0.19.3` (recommended: `0.20.1`)
3. **Fabric API** for `26.3` (tested with `0.169.4+26.3`)
4. **Herdr / `herdr-core` (`hc`)** installed and running locally — [https://herdr.dev](https://herdr.dev)

---

## Installation

1. Install **Fabric Loader `0.20.1`** for **Minecraft `26.3`** using your preferred launcher (Official Minecraft Launcher, Prism Launcher, Modrinth App, HMCL, etc.).
2. Download **[Fabric API](https://modrinth.com/mod/fabric-api)** for Minecraft `26.3` and place it in `.minecraft/mods/`.
3. Download the latest **`mcade-*.jar`** from [GitHub Releases](https://github.com/adietyachristian/minecraft-ade/releases/latest) and place it in `.minecraft/mods/`.
4. Ensure **`herdr-core` (`hc`)** is running on your computer.
5. Launch Minecraft! Click **`Herdr ADE`** in the top-right corner of the Title Screen or Pause Menu, press **`F8`**, or run **`/hc`** in chat.

---

## Keyboard Shortcuts & Controls

| Shortcut | Action |
| :--- | :--- |
| **`F8`** | Open / close the full-screen **Herdr ADE** terminal |
| **`F9`** | Toggle the compact corner **Agent Status HUD** |
| **`F10`** | Interact with the **3D Monitor or Voxel Agent NPC** under your crosshair |
| **`F12`** / **`Right Shift + Esc`** / **`Cmd + W`** | Close the **Herdr ADE** screen *(plain `Esc` passes straight into the terminal for `vim` & Claude Code)* |
| **`Cmd + 1–9`** | Switch active terminal hotbar slot (`1–9`) |
| **`Cmd + Left / Right`** | Cycle previous / next live terminal |
| **`Cmd + Shift + B`** | Jump directly to the next `BLOCKED` or `ERROR` agent (also clickable `!N` hotbar pill) |
| **`Cmd + D`** | Toggle 2-pane horizontal **Split Pane** view |
| **`Cmd + N`** | Open the **New Terminal / Agent** dialog (tagged with `herdr.space` & `where`) |
| **`Cmd + C`** | Copy the selected text (or visible terminal screen if nothing is selected) |
| **`Cmd + V`** | Paste clipboard into the terminal (supports bracketed paste) |
| **`Cmd + =`** / **`Cmd + -`** / **`Cmd + 0`** | Zoom terminal font in, out, or reset to `100%` (reflows `cols×rows` live) |
| **Click / Drag / Wheel** | Forward SGR mouse events to TUI apps (`?1000/?1002/?1003/?1006`), or drag to select text *(hold `Shift` to force local selection)* |
| **`Shift + PgUp / PgDn`** / **Mouse Wheel** | Scroll terminal history buffer (click `↓ Bottom` badge to snap back) |

> All keybinds (`F8`, `F9`, `F10`) can be rebound under **Options → Controls → Key Binds → Herdr ADE**.

---

## In-Game Commands (`/hc`)

| Command | Description |
| :--- | :--- |
| `/hc` or `/hc open [id]` | Open the full-screen ADE screen (optionally attaching to terminal `<id>`) |
| `/hc ls` | List all live Herdr terminals with statuses *(clickable to open)* |
| `/hc pin <id> [w] [h]` | Pin a **3D Live Terminal Monitor** on the block face you are looking at (optional size in blocks) |
| `/hc size <width> <height>` | Resize the targeted/nearest 3D monitor (blocks, e.g. `/hc size 5 3`) |
| `/hc scale <factor>` | Scale the targeted/nearest 3D monitor proportionally (e.g. `/hc scale 1.5`) |
| `/hc npc <id>` | Spawn a **3D Voxel Agent Avatar** at the block you are looking at |
| `/hc anchors` | List all 3D monitors and NPCs placed in the current world/server *(clickable)* |
| `/hc unpin` | Remove the targeted 3D monitor/NPC (or nearest within 8 blocks) |
| `/hc unpin all` | Clear all 3D anchors in the current world/server |
| `/hc run <command>` | Spawn a new persistent background terminal or agent via `hc` |
| `/hc space new <name> [folder]` | Create a new space (optionally bound to a folder path) |
| `/hc send <id> <text>` | Send text and Enter to a terminal |
| `/hc read <id>` | Print the last 12 lines of a terminal directly into Minecraft chat |
| `/hc kill <id>` | Terminate a terminal session |
| `/hc hud` | Toggle the compact corner Agent Status HUD |
| `/hc status` | Show `herdr-core` connection status, version, and agent counts |

---

## Build from Source

Requires **JDK 25** and **Gradle 9.9+** (no legacy Yarn/intermediary remapping — Minecraft `26.3` is unobfuscated):

```bash
git clone https://github.com/adietyachristian/minecraft-ade.git
cd minecraft-ade
JAVA_HOME=/path/to/jdk-25 gradle build
```

The compiled mod JAR will be output to `build/libs/mcade-<version>.jar`.

To run the unit test suite (VT100/ANSI emulator, SDL3 key encoder, 3D anchor store & raycast math, framed protocol header + live `hc` smoke test when `herdr-core` is running locally):

```bash
JAVA_HOME=/path/to/jdk-25 gradle test
```

---

## Security & Privacy

- **Local-only communication:** MCADE connects exclusively to your local `herdr-core` (`hc`) socket on your own machine. It does **not** send telemetry, analytics, or terminal output to any external server.
- **Multiplayer-safe & private:** 3D monitors and voxel agent NPCs are rendered **exclusively on your client**. Other players on a multiplayer server cannot see your terminals, execute commands on your machine, or interact with your agents.
- **No server mods or mixins:** MCADE modifies no vanilla bytecode (zero mixins) and requires no server-side installation.
- **Auditable open source:** Because it interacts with local shell sessions, the full source code is published under the MIT License so anyone can inspect and verify every line.

---

## Frequently Asked Questions (FAQ)

### Can I run Claude Code, Codex, or vim inside Minecraft?
Yes. MCADE includes a custom VT100/ANSI/256-color/truecolor terminal emulator with alternate screen buffer support, box-drawing Unicode glyphs via bundled JetBrains Mono, and proper `Esc`/`Ctrl`/`Alt`/arrow key forwarding. Plain `Esc` is intentionally sent to the terminal so TUI apps like `vim` and Claude Code behave natively.

### Does MCADE work on vanilla multiplayer servers?
Yes. MCADE is 100% client-side and uses zero server packets, blocks, or entities. You can monitor agents via the HUD (`F9`), open full-screen terminals (`F8`), or pin personal 3D wall monitors (`/hc pin`) in your base on any vanilla or Fabric multiplayer server.

### Do my AI coding agents stop when I close Minecraft?
No. Every terminal and agent runs inside `herdr-core` (`hc`) as a detached background process. You can close Minecraft, switch machines, or open the native Herdr desktop app and reattach to the exact same live sessions.

### How is MCADE different from ComputerCraft or CC:Tweaked?
ComputerCraft / CC:Tweaked simulate sandboxed in-game Lua computers that require a server-side mod and live inside the world save. MCADE is a client-side bridge to **real OS terminals and AI coding agents** managed by `herdr-core` (`hc`), requiring zero server mods.

### Do I need a custom Minecraft launcher?
No. MCADE works with any launcher that supports Minecraft `26.3` + Fabric Loader `0.20.1+` + Java `25` (including the Official Launcher, Prism Launcher, Modrinth App, and HMCL).

### Is Minecraft ADE legal, and does it work with official Minecraft?
Yes. Minecraft ADE is a 100% legal, open-source client-side Fabric mod under the MIT License. It contains zero Mojang/Microsoft game files or copyrighted assets and works seamlessly with **official Minecraft 26.3** (Official Launcher, Prism Launcher, Modrinth App, etc.). It is an independent community project and is not affiliated with or endorsed by Mojang or Microsoft.

### What if `herdr-core (hc)` is not running?
MCADE remains safe and playable — the ADE screen displays `herdr-core (hc) offline` with an automatic reconnection loop every 3 seconds, so starting `herdr-core` later connects automatically without restarting Minecraft.

---

## License & Credits

- **MCADE source code:** [MIT License](LICENSE) © 2026 Adietya Christian
- **Bundled font:** `JetBrains Mono Regular` — [SIL Open Font License 1.1](FONT-LICENSE-OFL.txt)
- **Backend runtime:** Powered by [Herdr / `herdr-core` (`hc`)](https://herdr.dev)
- **Modding framework:** [Fabric Loader & Fabric API](https://fabricmc.net)
- **Disclaimer:** Minecraft ADE is an unofficial community mod and is not affiliated with, endorsed by, or sponsored by Mojang AB or Microsoft.
