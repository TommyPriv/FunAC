# FunAC

Conservative anti-cheat for FunSMP, targeting Paper 26.4.1 and Java 25.

## Build
`mvn -B clean package` — output: `target/FunAC.jar`.

## Checks
FunAC uses deliberately generous thresholds and staff alerts only. It does not automatically kick, ban, or punish players. Reach and movement checks can be disabled or tuned in `plugins/FunAC/config.yml`. FastPlace is a light timing heuristic and should be reviewed before any action. Experimental AutoClicker and Scaffold checks are disabled by default.

### Geyser / Floodgate
Floodgate is optional. When its API is present, FunAC detects Floodgate players reflectively. Bedrock players are exempt from movement and reach checks by default because their input and movement characteristics differ. Do not remove these exemptions without testing your exact Geyser setup. FastPlace remains a low-confidence alert, never a punishment.

## Anti-Xray (important)
FunAC deliberately does **not** replace real blocks or send fake block states itself. The safe and performant solution is Paper's native Anti-Xray engine, which obfuscates block data sent to clients without changing the world. Enable Paper Anti-Xray in the server configuration, use engine mode 2, and configure hidden ore blocks plus stone/deepslate replacement blocks for the Overworld and Nether. The exact YAML schema can differ between Paper builds; copy the current schema from the generated `config/paper-world-defaults.yml` for your installed Paper build. Then restart the server. Do not install two packet obfuscators at once.

Example configuration shape (merge these values into the generated Paper world defaults; keep other existing settings):
```yaml
anticheat:
  anti-xray:
    enabled: true
    engine-mode: 2
    # Keep the height appropriate for your world generation.
    max-block-height: 320
    hidden-blocks:
      - coal_ore
      - deepslate_coal_ore
      - copper_ore
      - deepslate_copper_ore
      - iron_ore
      - deepslate_iron_ore
      - gold_ore
      - deepslate_gold_ore
      - redstone_ore
      - deepslate_redstone_ore
      - lapis_ore
      - deepslate_lapis_ore
      - diamond_ore
      - deepslate_diamond_ore
      - emerald_ore
      - deepslate_emerald_ore
    replacement-blocks:
      - stone
      - deepslate
```
Replace `Y` with the maximum build height used by your Overworld. For Nether worlds, configure that world's Paper settings separately and include ancient debris, nether gold ore and nether quartz ore in `hidden-blocks`; use netherrack as the replacement palette. Paper's exact accepted list and nesting are defined by the generated config for the installed build, so retain its generated schema if it differs.

Suggested policy:
- Hide diamond, emerald, gold, iron, copper, coal, redstone, lapis, and ancient debris.
- Include deepslate variants and Nether ores.
- Use stone and deepslate as the camouflage palette; include netherrack for Nether worlds.
- Keep container/chest visibility and exposed ores behaviour according to your server's desired balance.

Paper Anti-Xray is the part that makes ores appear as ordinary stone/deepslate to clients until legitimately exposed. It avoids client-specific fake-world logic and is the recommended Geyser-friendly path. Verify with a Java and Bedrock client after each Paper update.

## Region protection

Administrators can create persistent cuboid regions using block coordinates in the format `x,y,z`. Both coordinates are interpreted in the command sender's current world.

- `/protect <x,y,z> <x,y,z>` — protects the cuboid: players cannot break or place blocks there and players inside take no damage. Trapdoors cannot be opened or closed; normal doors remain usable.
- `/setwall <x,y,z> <x,y,z>` — creates an invisible movement barrier over the cuboid. Players cannot enter it and are pushed back at the boundary. The alias `/setwal` is also available.
- Protected regions and walls are stored in `plugins/FunAC/regions.yml` and survive restarts.
- `funac.protection.bypass` bypasses region protection and walls; `funac.admin` also bypasses them.

Example: `/protect 100,60,-20 120,90,10`. The two corners can be entered in either order. Commands are intended for in-game administrators.

## Player teleport requests

- `/tpa <player>` — asks to teleport to an online player.
- `/tpaccept` — accepts the incoming request and teleports the requester to you.
- `/tpdeny` — rejects the incoming request.
- `/tpcancel` — withdraws your outgoing request.
- Requests expire after 60 seconds by default; the sender has a 5-second cooldown. Both values and the feature toggle are configurable under `tpa` in `config.yml`.
- Commands work for Java and Geyser/Floodgate players through the normal server command system.

## Commands
- `/funac status`
- `/funac reload`

## Permissions
- `funac.admin` — status and reload
- `funac.alerts` — receive staff alerts
- `funac.bypass` — bypass checks

## Safety
No automatic punishment is implemented. A violation is a suspicion signal, not proof. Test with real latency, knockback, elytra, vehicles, liquids, and both client types before tightening thresholds.

## Staff audit commands

- `/playerinfo <name>` — lists known accounts that have connected using the same IP address. IP addresses are never displayed or stored in plaintext; the plugin stores a salted SHA-256 fingerprint only. This is an indicator, not proof that accounts belong to the same person (shared households, schools, VPNs and mobile networks can share addresses).
- `/commandhistory <name> [page]` — shows 10 recorded commands per page, newest first, with local server time. Up to 5,000 commands per player are retained.
- Permissions: `funac.playerinfo` and `funac.commandhistory` (both OP by default).
- Commands listed in `command-history.ignored-commands` are excluded to avoid collecting login credentials. Add any authentication/plugin command used on your server to this list before enabling history.
- Data files: `plugins/FunAC/audit.db` and `ip-salt.key`. Keep both private and back them up together. Deleting the salt prevents old IP fingerprints from being compared.

### Playerinfo status colors

`/playerinfo <name>` colors linked accounts by status:
- **Red** — currently banned in the server's Bukkit/Paper name ban list.
- **Yellow** — manually marked as suspicious in `player-info.suspicious-accounts` in `config.yml`.
- **Gray** — no ban and no manual suspicious flag.

A ban always takes priority over the suspicious list. Suspicion is intentionally a staff decision rather than an automatic accusation based only on a shared IP.
