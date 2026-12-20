# Mod projects

One Gradle subproject for each loader and Minecraft line. Each depends on [`watchtower-core`](../watchtower-core/) and adds the loader-specific tick metrics, commands and jar metadata.

Build from the repository root:

```bash
./gradlew :neoforge-1.21:build
./gradlew copyReleaseJars
```

`copyReleaseJars` builds `watchtower-neoforge-<version>+mc1.21.jar` and the recovery CLI jar, and copies both to `releases/<version>/`. The 1.21 Gradle project is `:neoforge-1.21`.

See [../CONTRIBUTING.md](../CONTRIBUTING.md) and [../docs/ROADMAP.md](../docs/ROADMAP.md).

## Loader matrix

| Loader | MC line | Folder | Release artifact | Status |
|--------|---------|--------|------------------|--------|
| NeoForge | 1.21.x | [`neoforge-1.21/`](neoforge-1.21/) | `watchtower-neoforge-*+mc1.21.jar` | Active |
| Fabric | 1.21.x | `fabric-1.21/` (planned) | `watchtower-neoforge-*+mc1.21-fabric.jar` | Planned, first in line |
| NeoForge | 26.x | not created | not decided | Planned, after Fabric 1.21 |
| Fabric | 26.x | not created | not decided | Planned, after Fabric 1.21 |
| Forge | 1.20.1 | not created | not decided | Planned, after 26.x |
| Fabric | 1.20.1 | not created | not decided | Planned, after 26.x |
| Paper and Purpur | not decided | not created | not decided | Planned, last |
| NeoForge | 1.20.x | [`neoforge-1.20/`](neoforge-1.20/) | none | Not planned. Unused stub, outside the Gradle build. |

Spigot and every 1.19.x target are not planned. See [../docs/ROADMAP.md](../docs/ROADMAP.md).

## Adding a new loader

1. Copy `neoforge-1.21/` to `mods/<loader>-<mc-line>/`.
2. Add `include` and `projectDir` lines in [`settings.gradle`](../settings.gradle).
3. Extend `copyReleaseJars` in the root [`build.gradle`](../build.gradle). The jars land in `releases/<version>/`.
4. Describe it in [CONTRIBUTING.md](../CONTRIBUTING.md).

Always use the root `./gradlew`. The mod subprojects are not Gradle roots of their own.
