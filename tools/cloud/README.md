# Development Server Scripts for Linux and Cloud VMs

These scripts run the mod development server (`./gradlew runServer`) without Windows-specific tools. They are intended for Ubuntu cloud sessions with four vCPUs and 16 GB of RAM, and can also run locally in Bash or Git Bash.

| File | Purpose |
|---|---|
| `setup-env.sh` | Installs JDK 25 into `/opt/jdk25`, sets Gradle properties and permissions. Keep setup around five minutes. |
| `autotest.sh <group>` | Runs a dev-server check group or bundle, such as `housesearch`, `builderchecks` or `mining`, and prints its results. Uses `vp-featurebundle59-final4-live`; the check groups accept world names listed in `dev/Checks090.java`. |
| `natural-run.sh <label> [sprints] [ticks] [tag]` | Runs a CTOV natural-world observation with seed 4242, no fixtures and server-side `tick sprint`. Set `VP_STATUS_DUMP=1` to append each sprint's `villagerplus status` and game time to `<log>.status`. |
| `cadence.py [--until=<tick>] <log> [...]` | Summarises mining sections per day, gaps between real steps in work windows, and what the villagers did during the longest gaps. Excludes night, breaks and storms. |
| `server.properties.template` | Development server settings template. The RCON password is a local test value. |

## Requirements

1. **JDK 25** (`JAVA_HOME`), Python 3 for `tools/rcon.py`, and network access to the Fabric, Modrinth, Minecraft, Gradle and Maven dependency hosts.
2. **Minecraft EULA:** The server starts only when `run/eula.txt` contains `eula=true`. Read the [Minecraft EULA](https://aka.ms/MinecraftEULA) and create the file yourself after accepting it. The scripts do not accept it for you.
3. Loom downloads and decompiles Minecraft on first startup. Allow several minutes.

## Examples

```bash
bash tools/cloud/setup-env.sh
echo "eula=true" > run/eula.txt          # only after reading and accepting the EULA
bash tools/cloud/autotest.sh housesearch
bash tools/cloud/natural-run.sh vp-natural111-test1 10 2400
```

Use separate ports for parallel worktrees, for example `VP_SERVER_PORT=25566 VP_RCON_PORT=25576`. The RCON tool reads `VP_RCON_PORT` and defaults to 25575.

## Limits

- No Minecraft client: these tests cannot verify visuals, board rendering, skins or controls.
- Natural runs use `forceload` in place of a nearby player. They are observational tests, not acceptance tests.
- The scripts had been tested in Git Bash on Windows, not on Linux, when this guide was written.
