> [中文](../setup.md) | **English**

# Environment Setup: MlogCli and Game File Paths

MindustryDevKit **bundles neither MlogCli nor the Mindustry game jar**. When using this toolkit for the first time (especially when an AI agent runs tasks), prepare external dependencies and configure paths according to this guide. Never hardcode local machine paths in source code, templates, or committed documentation; always use environment variables or `project.json` placeholders.

## Prerequisites

- **Java 17+**: `java -version` must work; setting `JAVA_HOME` is recommended.
- **Python 3.10+** (for running the `mindustry_devkit` Python toolchain).
- **Official `Mindustry.jar`**: Mindustry 8 build 160.x (this scaffolding is verified on 160.8).

## 1. Configure the Game Jar Path

Choose either option:

```powershell
# PowerShell (current session)
$env:MINDUSTRY_JAR = "C:\path\to\Mindustry.jar"
$env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
```

```bash
# bash / zsh
export MINDUSTRY_JAR=/path/to/Mindustry.jar
export JAVA_HOME=/path/to/jdk-17
```

Alternatively, edit your project's `project.json` and point `gameJar` to the actual path (the template defaults to `${MINDUSTRY_JAR}`, which reads the environment variable automatically).

Verify the path exists:

```powershell
Test-Path $env:MINDUSTRY_JAR
```

## 2. Download / Build MlogCli (External Dependency)

MlogCli is a standalone project and must be obtained separately:

- Repository: <https://github.com/DeterMination-Wind/MlogCli>
- If a release zip is available on GitHub Releases, download and extract it, ensuring the directory contains `bin/mlog.cmd` (`bin/mlog` on Linux/macOS) and `lib/MlogCli.jar`.
- Or build from source:

```powershell
git clone https://github.com/DeterMination-Wind/MlogCli
cd MlogCli
.\gradlew.bat assemble -PmindustryJar="$env:MINDUSTRY_JAR"
```

```bash
git clone https://github.com/DeterMination-Wind/MlogCli
cd MlogCli
./gradlew assemble -PmindustryJar="$MINDUSTRY_JAR"
```

Build outputs are typically located at `build/app/bin/mlog(.cmd)` and `build/distributions/MlogCli-*.zip`. If a development build does not have `MlogCli.jar` in the `lib/` sibling directory of `bin/`, extract the distribution zip or pass the actual `MlogCli.jar` path directly to `--mlog-cli`.

### Configure MlogCli's Own Game Path

MlogCli needs to know where `Mindustry.jar` is in order to perform vanilla validation. Run:

```powershell
$env:MLOG_CLI = "C:\path\to\MlogCli\bin\mlog.cmd"
# Save the game path and declare client compatibility (required for unrecognized clients; saved to ~/.mlogcli/config.yaml)
& $env:MLOG_CLI config --game-jar "$env:MINDUSTRY_JAR" --declare vanilla
# Verify the configuration works
& $env:MLOG_CLI probe
```

- If `config` fails with `game.declaration`, retry with `--declare vanilla` (for an official vanilla jar), `custom`, or `unsure`. In non-interactive environments, check `mlog config --help` and add `--non-interactive`.
- Setting `MINDUSTRY_JAR` alone will still be blocked by the declaration check; complete `config ... --declare ...` first.
- `verify-mlog` passes `--game-jar` explicitly when invoking MlogCli, but this **cannot bypass the declaration check**; MlogCli still needs either to recognize the jar or to have a declaration saved in `~/.mlogcli/config.yaml`.

## 3. Configure MindustryDevKit to Use MlogCli

Set `MLOG_CLI` to the path of `mlog.cmd` or `MlogCli.jar`:

```powershell
$env:MLOG_CLI = "C:\path\to\MlogCli\bin\mlog.cmd"
# Or point directly to the jar
# $env:MLOG_CLI = "C:\path\to\MlogCli\lib\MlogCli.jar"
```

Path resolution precedence in `verify-mlog`:

1. CLI flags `--game-jar` / `--mlog-cli`
2. `gameJar` / `mlogCli` (expanding `${VAR}` environment variables) and `javaHome` (for resolving `java`) in `--project project.json`
3. Environment variables `MINDUSTRY_JAR` / `MINDUSTRY_GAME_JAR` / `MLOG_CLI` / `JAVA_HOME`
4. If still missing, exit with an error explaining how to configure them (paths are never guessed)

Example (from a project root with environment variables or `project.json` configured):

```powershell
$env:PYTHONPATH = "C:\path\to\MindustryDevKit\src"
python -m mindustry_devkit verify-mlog --project project.json `
  --manifest map\dist\manifest.json --mlog-dir logic\mlog `
  --verify-dir logic\reports\verify --report logic\reports\verify.json
```

`--mlog-target` defaults to `world`; pass `--mlog-target processor` for standard logic processors.

You can also pass arguments explicitly:

```powershell
python -m mindustry_devkit verify-mlog --manifest map\dist\manifest.json --mlog-dir logic\mlog `
  --game-jar $env:MINDUSTRY_JAR --mlog-cli $env:MLOG_CLI `
  --verify-dir logic\reports\verify --report logic\reports\verify.json
```

## 4. AI Agent Pre-Flight Checklist

Before starting any build or verification, an AI agent should complete and verify:

- [ ] `java -version` is 17+; `java` / `javac` can be found via `JAVA_HOME` or `PATH`.
- [ ] `MINDUSTRY_JAR` points to an existing official `Mindustry.jar` (ask the user or read from project config; never guess paths).
- [ ] External MlogCli (<https://github.com/DeterMination-Wind/MlogCli>) is downloaded/built, or the user has confirmed an existing usable copy.
- [ ] `mlog config --game-jar <path> --declare vanilla` (or `custom`/`unsure`) has been run and verified with `mlog probe`; configuration is saved in `~/.mlogcli/config.yaml`.
- [ ] `MLOG_CLI` points to an existing `mlog.cmd` / `mlog` / `MlogCli.jar`; `verify-mlog --project project.json` resolves it cleanly.
- [ ] No local absolute paths are hardcoded into source code, templates, or committed docs; only environment variables or placeholders are kept.
- [ ] If any of the above cannot be confirmed, ask the user for the paths first rather than silently skipping real-runtime verification.
