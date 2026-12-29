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

Suggested policy:
- Hide diamond, emerald, gold, iron, copper, coal, redstone, lapis, and ancient debris.
- Include deepslate variants and Nether ores.
- Use stone and deepslate as the camouflage palette; include netherrack for Nether worlds.
- Keep container/chest visibility and exposed ores behaviour according to your server's desired balance.

Paper Anti-Xray is the part that makes ores appear as ordinary stone/deepslate to clients until legitimately exposed. It avoids client-specific fake-world logic and is the recommended Geyser-friendly path. Verify with a Java and Bedrock client after each Paper update.

## Commands
- `/funac status`
- `/funac reload`

## Permissions
- `funac.admin` — status and reload
- `funac.alerts` — receive staff alerts
- `funac.bypass` — bypass checks

## Safety
No automatic punishment is implemented. A violation is a suspicion signal, not proof. Test with real latency, knockback, elytra, vehicles, liquids, and both client types before tightening thresholds.
