# CeleryUtils
[![CI](https://github.com/QinCai-rui/Celery-Utils/actions/workflows/ci.yml/badge.svg)](https://github.com/QinCai-rui/Celery-Utils/actions/workflows/ci.yml) [![Release](https://github.com/QinCai-rui/Celery-Utils/actions/workflows/release.yml/badge.svg)](https://github.com/QinCai-rui/Celery-Utils/actions/workflows/release.yml)

A modular Minecraft plugin for **PaperMC** servers. Each feature is a self-contained module that can be independently enabled or disabled via `config.yml`. Built with Java 21.

## Quick Start

```bash
mvn -B -ntp package
```

Place the JAR from `target/` (or [releases](https://github.com/QinCai-rui/Celery-Utils/releases/latest)) into your server's `plugins/` folder. Start the server once to generate config files, then configure `plugins/CeleryUtils/config.yml` and individual `modules/*/config.yml` files. Run `/celeryutils reload` to apply changes while the server is running.

The root file contains only switches. On upgrade, CeleryUtils backs up changed files under `backups/` and moves AFK, database, and updater settings into their module folders. Restart to change database connections.

## Modules

| Module               | Description                           | Deps      |
|----------------------|---------------------------------------|-----------|
| **Discord Link**     | Link MC to Discord via 6-digit code   | JDA, DB   |
| **Discord Whitelist**| Manage whitelist via Discord channel  | JDA, DB   |
| **Economy Perms**    | Grant/purchase perms based on balance | Vault     |
| **Death Penalty**    | XP/money penalty on death             | Vault(*)  |
| **Loadout**          | Separate creative builder inventory   | DB        |
| **Vanilla Tweaks** | XP, discoveries, displays, player history and optional totems | — |
| **Essentials**       | /killall, /gm, /tempban, MOTD | — |
| **Spawn Protection** | Building, mob spawning, and PvP rules at spawn | — |
| **AFK**              | Manual and automatic AFK protection   | —         |
| **Areas**            | Configure builder access, pushing and fall damage in cuboids | PlaceholderAPI (optional) |
| **Nether Roof**      | Block Nether roof access at Y=128     | —         |
| **Chunk Loader Guard** | Stop unattended portal loops       | —         |
| **Farm Animals**     | Pause selected idle goals in dense livestock groups | Paper mob goals |

### Protect world spawn

1. Set `modules.spawn-protection.enabled: true` in the root config. Enable the areas you want in the [spawn protection settings](src/main/resources/modules/spawn-protection/config.yml).
2. Set `spawn-protection=0` in `server.properties` and restart. Vanilla can reject mining before CeleryUtils sees the break. CeleryUtils never edits that file.
3. Check spawn as a non-operator. The default radius of 16 covers a 33×33 square at every height. The square follows the world's spawn, not beds or a separate `/spawn` warp.

On upgrade, CeleryUtils backs up the old settings and moves spawn protection out of Essentials. Each area has its own `world`, `radius`, optional `center.x` and `center.z`, and `existing-blocks`. A radius of 32 centered at X -8, Z -4 covers X -40 through 24 and Z -36 through 28, inclusively. The End arrival platform can regenerate and replace protected blocks in its footprint.

To protect a custom dimension, add `custom-worlds` to `modules/spawn-protection/config.yml` or replace the empty `custom-worlds: {}`. Change the example coordinates to the return portal's X and Z. Omit `center` to follow world spawn.

```yaml
custom-worlds:
  deep-blue:
    enabled: true
    world: 'kattersstructures:deep_blue'
    center: {x: 0, z: 0}
    radius: 16
  mining:
    enabled: true
    world: MiningWorld
```

Use a unique label without dots for each entry. Set `enabled: true` and `world` for each custom area. All areas accept the same options. `primary` selects the first loaded world. `nether` and `end` select the first world with the corresponding environment. Other values match a Bukkit world name first, then a namespaced dimension key.

Run `/cu reload` after editing or loading a world. CeleryUtils logs and skips unresolved worlds and duplicates. The first valid enabled area wins, in order: `overworld`, `nether`, `end`, then custom entries in file order.

Grant spawn builders both `celeryutils.loadout` and the configured `bypass-permission` (default `celeryutils.spawn.bypass`). Their bypass works only during an active `/build` or `/loadout` session. Returning to survival restores normal spawn protection, including for blocks they placed while building. Creative mode alone does not activate a session.

For unrestricted spawn access, grant `celeryutils.spawn.bypass.full` explicitly. It works independently of builder mode and the normal bypass permission. Operators and `celeryutils.admin` holders do not get full bypass automatically. If you change `bypass-permission`, append `.full` to that custom permission for unrestricted access. A blank setting disables both.

The shared `block-hostile-spawns` rule uses `hostile-spawn-reasons`. `block-portal-spawns` stops portals from generating zombified piglins. Per-area `block-mob-portal-travel` blocks mobs from entering portals inside protected bounds and arriving at protected portals; it defaults to true. Players, items and other non-mobs can still travel. Per-area movement and target rules can also restrict existing mobs. `block-spawn-eggs` restricts spawn eggs. `bypass-spawn-eggs` lets builders use them.

`block-pvp` stops player damage if either player is inside spawn. With `bypass-pvp` enabled, both players can fight if either currently has spawn bypass. Set `bypass-pvp: false` to apply the restriction to builders too.

Each area's `block-cross-boundary-player-mob-damage` prevents players damaging mobs across its boundary in either direction. `block-internal-player-mob-damage` prevents damage when both are inside. Both default to true. Players with active spawn bypass can damage mobs inside spawn and across its boundary in either direction, even when `bypass-pvp` is false. Projectile attacks use the launch position; harmful potions and player-caused ignition are also restricted. Lingering potion clouds retain the launch position when available, otherwise use the cloud position. Attacks wholly outside remain allowed.

Enable protection before players build. Minecraft saves block states without placement history. Staff placements are protected. If `prevent-placement` is disabled, successful placements by players without active bypass are recorded in each chunk and remain removable. Matching `existing-blocks` exceptions also remain removable. To restrict operators too, clear `bypass-permission`.

Markers written by older versions did not distinguish staff from other players, so this version ignores them. Add verified old player builds to `existing-blocks` if they should remain removable.

For an existing world, compare a copy with untouched terrain. Add verified exceptions under the area's `existing-blocks`, one string per block, such as `"-12 63 7 COBBLESTONE"`. The coordinates and material must both match. A different seed, generator, decoration order, or natural growth can produce differences unrelated to players. Review the list after moving spawn or editing the world offline.

Falling blocks can settle inside spawn. Incoming blocks normally drop as items. The dragon egg stays still when mined. Wooden doors and fence gates are usable. To allow other public facilities, add their materials to `usable-blocks`. Protection does not restore missing terrain, prevent a wall outside the boundary, or stop commands and plugins that edit blocks without firing events. Check that players can walk out before opening an existing spawn.

### Switch from Vanilla Refresh to Vanilla Tweaks

1. Stop the server and back up the world and `plugins/CeleryUtils`.
2. Move Vanilla Refresh out of `world/datapacks`. Keep the scoreboard, player stats and advancement files in place.
3. In `plugins/CeleryUtils/config.yml`, set `modules.vanilla-tweaks.enabled` to `true`.
4. Start the server. Check the `Vanilla Tweaks imported` log entry for the profile count and last member number.
5. Back up `plugins/CeleryUtils/modules/vanilla-tweaks/players.json` with the world. The module reads that file on subsequent starts.

The first import matches players by UUID, including offline players. It preserves member numbers, death counts, survival time, last death coordinates and discoveries.
The module uses Minecraft playtime to advance the survival timer, so time offline does not count.

Edit [the module settings](src/main/resources/modules/vanilla-tweaks/config.yml) under `plugins/CeleryUtils/modules/vanilla-tweaks/` and run `/cu reload`.
Each feature has a switch. To wear a banner, hold it with an empty helmet slot and sneak three times within one second.
Crop XP applies to player harvests. The module removes old crop markers as chunks load.

The independent `modules.vanilla-tweaks.totems` switch inherits the old `modules.totemenhancements.enabled` value.
Totem permissions, messages and behavior still use `modules/totemenhancements/config.yml`.
When DiscordSRV is installed, public totem activations use its `MinecraftPlayerDeathMessage` template and `deaths` channel, falling back to its main chat channel. Disabling the death template also disables this relay. Private activation messages stay in Minecraft.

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

Edit `plugins/CeleryUtils/modules/afk/config.yml` and run `/cu reload`.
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

### Areas

Enable `modules.areas.enabled` and configure cuboids in `modules/areas/config.yml`.
Bounds are inclusive block coordinates. Use a world name or `primary`, `nether`,
or `end`. Each area can allow [builder mode](#builder-areas) and independently disable player pushing and fall damage.
Overlapping areas combine their rules. Reload with `/cu reload`.

Disabling pushing also disables collision with other entities. If PlaceholderAPI
is installed, `%celeryutils_no_push%` returns `true` while the player is in an
area that disables pushing and `false` otherwise. A proxy or scoreboard plugin
may also need its own collision rule.

### Chunk loader guard

Enable `modules.chunk-loader-guard.enabled` in `plugins/CeleryUtils/config.yml` and run `/cu reload`.
Items, mobs, minecarts and other non-player entities can enter Nether portals, End portals
and End gateways only when a player is within simulation distance of the entrance in that world.
The End exit portal is exempt by default so items can return to world spawn. Set `allow-end-exit: false` in `modules/chunk-loader-guard/config.yml` to guard it too. Players can always travel.
Custom portals, plugin tickets and administrator force-loads are unaffected.

To also stop ender pearls from loading chunks, set `misc.legacy-ender-pearl-behavior` to
`true` in Paper's `config/paper-world-defaults.yml` and restart. Check for per-world overrides.
This also restores the older behavior where pearls are not saved with the player on logout.

### Farm animals

Set `modules.farm-animals.enabled: true` in `plugins/CeleryUtils/config.yml` and run `/cu reload`.
The module is off by default. Adjust [the farm animal settings](src/main/resources/modules/farm-animals/config.yml)
in `plugins/CeleryUtils/modules/farm-animals/config.yml`.

The default scan counts animals of the same species within a four-block sphere, including the animal itself.
It takes a position snapshot every 100 ticks and spreads evaluation across the following 100 ticks.
New animals and density changes can take up to two intervals to take full effect. The snapshot itself is collected in one tick.
At 13 animals, a stable half stop wandering. At 25, all stop wandering and looking around. At 49,
they also stop the idle goal that looks at players. These thresholds, the radius, interval, and species are configurable.

The module removes only the listed vanilla idle goals. It does not disable AI or remove breeding,
food-following, panic, swimming, or sheep grass-eating goals. Named, leashed, mounted, and breeding
animals are exempt; right-clicking or damaging an animal restores its idle goals for one interval.
Exemptions for goal changes are rechecked when the animal is evaluated, so a name, leash, or mount
change without an interaction can take up to one interval to restore goals. The module restores saved
goals at their original priorities on unload, reload, or disable. It checks server internals before
enabling and turns itself off if the required priority lookup is unavailable. Other plugins that change
the same goals while they are paused can conflict with restoration.

`/cu farmanimals` requires `celeryutils.admin` and reports the number of managed animals, paused goals,
evaluations, and whether the optional collision agent is active. It also reports skipped pushes when the agent is active.

#### Optional collision agent

The optional agent reduces pushing only when **both** animals have reached `collision-from` of their
own species, default 25. Different species can be paired if both meet their own threshold. Named, leashed,
mounted, and breeding animals are checked again at the moment of the push. Players and unmarked animals
retain ordinary pushing. Density marks are temporary and use the same snapshot schedule as idle goals.

This agent supports only Purpur **26.3 build 2662** with the exact `LivingEntity` class hash in the agent
source. Other builds receive no patch. It is not a Bukkit plugin and is not compatible with Folia.
The agent intercepts `LivingEntity.doPush` after Purpur has gathered collisions and checked entity cramming.
It does not change the collision list, the cramming gamerule, or Paper's collision limits. Skipped pushes
still consume Paper's collision budget and do not avoid collision-list or cramming checks. They can leave
animals more tightly packed and therefore make cramming deaths more likely. Existing collision
rules and other server patches can still alter these guarantees. The agent adds a check to every living
entity push, including when no animals qualify. CPU savings have not been established and depend on the workload.

To build and install it for a test server:

1. Build CeleryUtils with `mvn -B -ntp package` and build the agent with `mvn -B -ntp -f collision-agent/pom.xml package`.
2. Put the CeleryUtils JAR in the test server's `plugins/` directory. Keep `collision-agent/target/celery-collision-agent-1.0.0-SNAPSHOT.jar` outside `plugins/`.
3. Add `-javaagent:/absolute/path/celery-collision-agent-1.0.0-SNAPSHOT.jar` before `-jar` in the test server's Java command.
4. Enable the farm animal module, set `reduce-pushing: true` in its config, and start the test server.
5. Check the agent log and `/cu farmanimals`. Compare server performance and farm behavior against the same test world without the agent before considering deployment.

To stop reducing pushes without a restart, set `reduce-pushing: false` and run `/cu reload`.
To remove the agent completely, remove the `-javaagent` option and restart. If the agent cannot patch the
exact server class or the plugin cannot connect to it, pushing remains unchanged. The agent also requires
a writable Java temporary directory at startup. Keep backups and test with the other installed plugins.

The isolated server probe in `collision-agent/src/test/server/run-probe.sh` builds a disposable world,
uses no player clients, and deletes it on exit. Build both JARs first, then set `JAVA_HOME`, `PURPUR_RUNTIME`
to an unpacked Purpur 2662 runtime, and `PURPUR_JAR` to its bootstrap JAR before running the script with `bash`.

### DiscordSRV whitelist hooks

A new player tries to join, sends DiscordSRV's code to the bot, then reconnects. DiscordSRV handles linking, nickname sync and chat. Celery Utils adds only the exact UUID that received the code. No second bot token is needed.

1. Keep the Minecraft whitelist on. In Celery Utils set `modules.discordsrv-whitelist.enabled` to `true`. Disable `modules.discord-whitelist-channel.enabled` and `modules.discord-link.enabled` when retiring the separate username and code flows.
2. In DiscordSRV's `linking.yml`, enable **Require linked account to play**, use `AsyncPlayerPreLoginEvent` so the code appears before the whitelist check, and disable **Whitelisted players bypass check**. Keep the Discord membership requirement and review bypass names. Make sure the prompt names the actual link channel or tells players to DM the bot.
3. Append these commands to the corresponding lists in DiscordSRV's `config.yml`, preserving any other commands. Restart with both plugins installed.

```yaml
MinecraftDiscordAccountLinkedConsoleCommands:
  - "celeryutils:celeryutils discordsrv link %minecraftuuid% %discordid%"
MinecraftDiscordAccountUnlinkedConsoleCommands:
  - "celeryutils:celeryutils discordsrv unlink %minecraftuuid% %discordid%"
```

Celery Utils remembers the name from the blocked join for up to 15 minutes. It uses a cached profile only when its UUID matches. If the server has no matching profile yet, the first successful join fills in the name without removing whitelist access.

The hooks accept server console commands only. Existing links are not replayed. Keep the current whitelist during migration. Unlink removes a grant only if the UUID and Discord ID match a record in `discordsrv_whitelist`. Entries already present at link time remain unmanaged. To roll back, remove the two commands and disable the hook. This leaves existing grants in place.

**Offline accounts:** If AuthMe runs after the code is shown, someone else can claim an unlinked name before its owner. The code proves access to that connection only. The hooks rely on DiscordSRV for link policy. The old username channel's role rules and quota do not apply. DiscordSRV checks guild membership on login, separately from granting the whitelist entry.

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
| `/build` (`/loadout`)          | `celeryutils.loadout`    | Loadout  |
| `/afk`                       | `celeryutils.afk`       | Essent.  |
| `/killall [cat] [world]`     | `celeryutils.killall`   | Essent.  |
| `/gm <0\|1\|2\|3\|name>`     | —                       | Essent.  |
| `/tempban <p> <dur> [r]`     | `celeryutils.tempban`   | Essent.  |
| `/kickall [reason]`          | `celeryutils.kickall`   | Essent.  |

`/tempban` accepts online players and offline players whose names are in the server's player cache. For example, `/tempban Steve 2h30m Griefing`.

## Permissions

| Permission                       | Default | Use                |
|----------------------------------|---------|--------------------|
| `celeryutils.admin`              | op      | Admin commands     |
| `celeryutils.update`             | op      | Update notify      |
| `celeryutils.afk`                | **true**| /afk command       |
| `celeryutils.afk.bypass`         | op      | Skip auto-kick     |
| `celeryutils.deathpenalty.bypass`| op      | Skip death penalty |
| `celeryutils.totem`              | op      | Totem features     |
| Others (loadout, killall, etc.)  | op      | See plugin.yml     |

## Database

Supports **SQLite** (default) and **MySQL**. Configure connections in `modules/database/config.yml`.

| Table                 | Module             |
|-----------------------|--------------------|
| `discord_links`       | Discord Link       |
| `discord_whitelist`   | Discord Whitelist  |
| `economy_permissions` | Economy Permissions|
| `loadout_recovery`    | Loadout recovery   |
| `pvp_loadouts`        | Legacy data (retained) |

## Build & Development

- **Java 21** + **Maven**
- Paper API `1.21.4-R0.1-SNAPSHOT`
- JDA and HikariCP are shaded into the final JAR
- Version auto-stamped in CI (`YY.MM.DD-<branch>.<sha>`) and releases (`YY.MM.DD-dev.<run>.<sha>`)
- CI runs on every push/PR; releases push to `main`

## Builder loadout

Enable `modules.loadout.enabled` in `config.yml` and grant trusted builders `celeryutils.loadout` (operators by default). `/build` and `/loadout` toggle creative building from survival. The survival inventory, selected hotbar slot and experience are stored in the existing database before switching, and restored on exit, disconnect, restart or respawn. Exiting does not require the permission. The old PvP module switch migrates to the new switch; its database and files are retained, but its PvP gear and `/pvp` command are no longer used. Spawn PvP protection is independent.

Builder items are discarded on exit; dropping, pickup, container access and placing inventory blocks are restricted while building. Creative mode can still alter the world and interact with other plugins, so grant the permission only to trusted builders. If recovery fails, the player is disconnected and the recovery record is retained; restore database access and resolve cancelled game mode changes before they rejoin. The last survival snapshot is retained until the next builder session. Only a matching session marker in the player file triggers recovery. Keep database and player data backups.

Builders can sneak to place signs and other building blocks against storage. Opening storage, inserting food into campfires and placing inventory blocks remain restricted. Builders can mount boats and horses with an empty hand and use leads.

CU marks mobs created during `/build` or `/loadout` through spawn eggs, buckets, constructed golems and withers, thrown eggs, hatchable blocks and builder-placed spawners. Marked mobs drop no items or death XP, even after the builder leaves, the mob moves or the server restarts. They cannot pick up loose items or be captured in buckets. Transformations and bred offspring inherit the marker. Breeding a marked mob awards no XP.

Paper omits the player from creature spawn events. CU matches direct uses by tick, world, location and spawn reason. Existing mobs and unrelated plugin summons are outside this check.

The EssentialsC 4.3.7 random teleport menu is recognized by its opening method and inventory shape. Other plugins can opt in through `safe-menu-holders` in `modules/loadout/config.yml`. List exact Java inventory holder class names for trusted virtual chest menus. Menu buttons can run plugin code, while normal inventory clicks and dragging cannot transfer items. Leave shops, kit claims, auctions and virtual storage off this list. A title alone never grants access.

### Builder areas

By default, builders can use `/build` and `/loadout` anywhere. To limit both commands to approved locations, enable `modules.areas.enabled` and `modules.loadout.enabled` in the main config. Add `allow-build: true` to each approved area in `modules/areas/config.yml`. For example, this area covers a 65 × 65 square centered at X 0, Z 0 in the primary world.

```yaml
areas:
  spawn:
    world: primary
    min: {x: -32, y: -64, z: -32}
    max: {x: 32, y: 319, z: 32}
    allow-build: true
```

Set `restrict-to-areas: true` in `modules/loadout/config.yml` and run `/cu reload`. Builders still need `celeryutils.loadout`. If Areas is disabled or no valid area allows building, nobody can enter builder mode. Spawn bypass does not override this limit.

Builders can move between adjoining approved areas. The plugin checks active builders every tick. Leaving the approved space ends builder mode and restores the survival inventory. Builders can always use either command to exit. The area setting applies only to the loadout session. It does not grant permission to edit protected spawn blocks or restrict ordinary survival play.

Restricted builders cannot reach outside the approved area to place or break blocks, launch projectiles, place TNT or end crystals, or detonate beds and respawn anchors in unsafe dimensions. Keep builder access limited to trusted players. Indirect effects such as redstone triggering existing TNT can still affect nearby blocks. Area bounds are fixed, so update them if spawn moves.

## License

GNU General Public License v3. See [LICENSE](LICENSE).
