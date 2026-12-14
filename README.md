# CeleryUtils
[![CI](https://github.com/QinCai-rui/Celery-Utils/actions/workflows/ci.yml/badge.svg)](https://github.com/QinCai-rui/Celery-Utils/actions/workflows/ci.yml) [![Release](https://github.com/QinCai-rui/Celery-Utils/actions/workflows/release.yml/badge.svg)](https://github.com/QinCai-rui/Celery-Utils/actions/workflows/release.yml)

A modular Minecraft plugin for **PaperMC** servers. Each feature is a self-contained module that can be independently enabled or disabled via `config.yml`. Built with Java 21.

## Quick Start

```bash
mvn -B -ntp package
```

Place the JAR from `target/` (or [releases](https://github.com/QinCai-rui/Celery-Utils/releases/latest)) into your server's `plugins/` folder. Start the server once to generate config files, then configure `plugins/CeleryUtils/config.yml` and individual `modules/*/config.yml` files. Run `/celeryutils reload` to apply changes while the server is running.

## Modules

| Module               | Description                           | Deps      |
|----------------------|---------------------------------------|-----------|
| **Discord Link**     | Link MC to Discord via 6-digit code   | JDA, DB   |
| **Discord Whitelist**| Manage whitelist via Discord channel  | JDA, DB   |
| **Economy Perms**    | Grant/purchase perms based on balance | Vault     |
| **Death Penalty**    | XP/money penalty on death             | Vault(*)  |
| **PvP Module**       | Toggleable PvP with gear loadouts     | DB        |
| **TotemEnhancements**| Inventory totem activation + broadcast| —         |
| **Essentials**       | /killall, /gm, /tempban, MOTD         | —         |
| **AFK**              | Manual and automatic AFK protection   | —         |
| **Nether Roof**      | Block Nether roof access at Y=128     | —         |
| **Chunk Loader Guard** | Stop unattended portal loops       | —         |

### AFK

Enable `modules.afk.enabled`. When migrating from EssentialsC, disable its AFK system
and both `afk` and `afklist` in its commands file before restarting. Existing
`essentialsc.afk`, `essentialsc.afklist`, `essentialsc.afk.bypass.auto` and
`essentialsc.afk.bypass.kick` permissions are reused when registered. Otherwise
use the same names with the `celeryutils.` prefix.

Use `/afk` to toggle protection or `/afklist` to list away players. Manual entry
defaults to a 60-second cooldown. Returning is immediate. Automatic entry defaults to
30 seconds of inactivity and kicking defaults to 600 seconds away. Set
`timeout-seconds` or `kick-timeout-seconds` to -1 to disable that timer.
Holding a movement key while riding keeps you active. Passive pushes and riding
without input do not. Turn the camera, use inventory controls, press a movement
key, interact, chat or use `/afk` to return. Older clients without movement
input reporting can use `/afk`. Changes are logged without public broadcasts.

Edit `modules.afk` in `plugins/CeleryUtils/config.yml` and run `/cu reload`.
Reloading settings preserves current AFK sessions and their start times.
Disabling the entire module ends protection.

- `freeze-player` cancels position changes. `prevent-collisions` separately disables
  entity collisions. Damage, targeting and item pickup each have their own switch.
- `wake-on` controls movement keys, turning, chat, commands, interactions, attacks
  and inventory actions. A disabled interaction, attack or inventory action is
  cancelled while AFK. Camera turns wake players by default on new installs. Existing
  installs can set `wake-on.camera-turn: true`. Server rotation corrections may
  also count as turns. The manual toggle always works.
- `blocked-commands` takes command names without slashes. Namespaces are ignored.
  `manual-cooldown-seconds: 0` removes the cooldown.
- `messages` contains plain text. Use `{seconds}` in the cooldown message and
  `{player}` in announcements. Title, tab prefix, broadcasts and logging are optional.

### Chunk loader guard

Enable `modules.chunk-loader-guard.enabled` in `plugins/CeleryUtils/config.yml` and run `/cu reload`.
Items, mobs, minecarts and other non-player entities can enter Nether portals, End portals
and End gateways only when a player is within simulation distance of the entrance in that world.
This stops unattended portal loops once existing tickets expire. Players can always travel.
Custom portals, plugin tickets and administrator force-loads are unaffected.

To also stop ender pearls from loading chunks, set `misc.legacy-ender-pearl-behavior` to
`true` in Paper's `config/paper-world-defaults.yml` and restart. Check for per-world overrides.
This also restores the older behavior where pearls are not saved with the player on logout.

### Discord whitelist

Send one Minecraft username per message. Click **Undo** on the bot reply to remove your entry and free its slot. Only the requester can use the button. Deleting messages leaves the whitelist alone. For older entries, send `!remove WrongName` with the original spelling.

### Nether Roof

Set `modules.nether-roof.enabled` to `true` in `plugins/CeleryUtils/config.yml` and run `/cu reload`.
This applies to all players in Nether worlds. It cancels roof-bound teleports, including ender
pearls and portals. Players can still move down or leave the Nether.

The module remembers the last safe Nether block during each session. It checks the floor,
headroom and loaded chunk again before returning an airborne player. If someone is already on
the roof with no usable saved block, it looks below them in the same column. If that fails,
movement across the roof is blocked. Keep server-side ceiling protection as a fallback.

## Commands

| Command                      | Permission              | Module   |
|------------------------------|-------------------------|----------|
| `/celeryutils` (`/cu`)       | `celeryutils.admin`     | Core     |
| `/pvp toggle\|gear`          | `celeryutils.pvp`       | PvP      |
| `/afk`                       | `celeryutils.afk`       | Essent.  |
| `/killall [cat] [world]`     | `celeryutils.killall`   | Essent.  |
| `/gm <0\|1\|2\|3\|name>`     | —                       | Essent.  |
| `/tempban <p> <dur> [r]`     | `celeryutils.tempban`   | Essent.  |
| `/kickall [reason]`          | `celeryutils.kickall`   | Essent.  |

## Permissions

| Permission                       | Default | Use                |
|----------------------------------|---------|--------------------|
| `celeryutils.admin`              | op      | Admin commands     |
| `celeryutils.update`             | op      | Update notify      |
| `celeryutils.afk`                | **true**| /afk command       |
| `celeryutils.afk.bypass`         | op      | Skip auto-kick     |
| `celeryutils.deathpenalty.bypass`| op      | Skip death penalty |
| `celeryutils.totem`              | op      | Totem features     |
| Others (pvp, killall, etc.)      | op      | See plugin.yml     |

## Database

Supports **SQLite** (default) and **MySQL**. Configured via `config.yml`.

| Table                 | Module             |
|-----------------------|--------------------|
| `discord_links`       | Discord Link       |
| `discord_whitelist`   | Discord Whitelist  |
| `economy_permissions` | Economy Permissions|
| `pvp_loadouts`        | PvP Module         |

## Build & Development

- **Java 21** + **Maven**
- Paper API `1.21.4-R0.1-SNAPSHOT`
- JDA and HikariCP are shaded into the final JAR
- Version auto-stamped in CI (`YY.MM.DD-<branch>.<sha>`) and releases (`YY.MM.DD-dev.<run>.<sha>`)
- CI runs on every push/PR; releases push to `main`

## License

GNU General Public License v3. See [LICENSE](LICENSE).
