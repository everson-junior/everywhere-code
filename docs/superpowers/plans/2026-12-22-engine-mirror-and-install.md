# Engine Mirror (Azure -> GitHub) and IDE Install Plan

> **For agentic workers:** Execute inline in the current session. Steps use checkbox syntax.

**Goal:** Stop distributing the Azure DevOps PAT. A GitHub workflow is the only place that reads the private feed. It republishes `@deepseek-ai/dsh` and its private dependencies as GitHub Release assets. The IDEs (VS Code, Eclipse, IntelliJ, Visual Studio) install from those assets with no credentials.

**Scope:** `vscode/`, `eclipse/`, `intellij/`, `visualstudio/`, `scripts/`, `.github/workflows/` in this repository. RAD Studio is out of scope.

**Decisions (2026-12-22):**
1. The engine can be distributed publicly, so a public GitHub repository is used.
2. Azure feed: organization `totvstfs`, project `VD-Plataforma`, feed `npm-artifacts`, scope `@deepseek-ai`, package `@deepseek-ai/dsh`.
3. Minimum Node: `24.22.3` (`engines.node: ">=24.22.3"`). The workflow also uses this version.
4. The public npm install option (`@everywhere-harness/ewh` and legacy fallbacks) is removed from every IDE.
5. `--force` stays on `npm install -g`.
6. Distribution repository: this repository, `everson-junior/everywhere-code` (public). Engine releases live next to the plugin releases. The rules below keep them separate.

**Coexistence rules with the plugin releases (`release.yml`):**
- Engine tags use the prefix `engine-v*` (immutable, one per version) plus a single moving tag `engine-current`. `release.yml` listens to `push: tags: v*`, which does not match `engine-*`.
- `release.yml` also runs on `release: published`. Add a guard to every job so creating an engine release does not start a plugin build: `if: github.event_name != 'release' || !startsWith(github.event.release.tag_name, 'engine-')`.
- Engine releases are always created with `--latest=false`. `releases/latest` stays with the plugins, and the IDEs never use it for the engine.
- The IDEs read only `releases/download/engine-current/engine-manifest.json`. The manifest points to absolute URLs of the immutable `engine-v<version>` assets.
- Extend `scripts/validate-release.py` to fail when `release.yml` lacks the `engine-` guard.

**Source of truth (today, manual script):**
- Feed: `https://pkgs.dev.azure.com/totvstfs/VD-Plataforma/_packaging/npm-artifacts/npm/registry/`
- Registry prefix (`.npmrc`): `//pkgs.dev.azure.com/totvstfs/VD-Plataforma/_packaging/npm-artifacts/npm/registry/`
- Endpoint prefix (`.npmrc`): `//pkgs.dev.azure.com/totvstfs/VD-Plataforma/_packaging/npm-artifacts/npm/`
- Package: `@deepseek-ai/dsh` (current version `2.0.6`), binary `dsh`, port `3080`
- Install scripts allowed: `@deepseek-ai/dsh-subprocess-local,koffi,node-pty,protobufjs`
- Install: `npm install -g @deepseek-ai/dsh@<v> --force [--allow-scripts=...]`
- Uninstall: kill the listener on 3080, `npm uninstall -g @deepseek-ai/dsh`, clean `~/.npmrc`

---

## Architecture

```mermaid
flowchart LR
    subgraph GitHub [GitHub - everson-junior/everywhere-code]
        S[(Secret AZURE_ARTIFACTS_PAT<br/>environment azure-feed)]
        W[Workflow publish-engine.yml]
        R[Release engine-v2.0.6<br/>dsh.tgz + deps .tgz<br/>engine-manifest.json + SHA256SUMS]
        C[Release engine-current<br/>engine-manifest.json + install-engine.ps1]
        P[Releases v* - plugins<br/>releases/latest]
    end
    AZ[(Azure Artifacts<br/>npm-artifacts)]
    NPM[(registry.npmjs.org<br/>koffi, node-pty, protobufjs...)]
    S --> W
    W -- npm pack com PAT --> AZ
    W -- reescreve deps privadas para URLs do Release --> R
    subgraph User [Máquina do usuário]
        EXT[Extensão VS Code / Eclipse / IntelliJ / VS]
    end
    R -- promote --> C
    EXT -- 1. manifest --> C
    EXT -- 2. dsh.tgz, confere SHA-256 e npm install -g --> R
    EXT -. deps públicas .-> NPM
```

Key idea: `npm pack` only covers the main package. Its private dependencies (at least `@deepseek-ai/dsh-subprocess-local`) would still be fetched from Azure and fail with 401. The workflow therefore packs every private dependency too and rewrites their `package.json` references to immutable Release URLs. Public dependencies keep resolving from npmjs. Native modules (`node-pty`, `koffi`) still compile or download prebuilds on each user's machine, exactly like today.

---

## Part 1: GitHub (publishing side)

### Task 1.1: Repository setup (`everson-junior/everywhere-code`)

**Files:**
- Modify `.github/workflows/release.yml` (the `engine-` guard on every job)
- Modify `scripts/validate-release.py` (check the guard)

- [x] Create the environment `azure-feed` with required reviewers, restricted to the `main` branch. Store the secret `AZURE_ARTIFACTS_PAT` there (Azure PAT with only `Packaging (Read)`, org `totvstfs`, with an expiry date). An environment secret is invisible to the plugin workflows and to forks/PRs.
- [ ] Add a tag ruleset for `engine-v*`, so only maintainers can create or delete it. `engine-current` is updated only by the workflow.
- [x] Add the guard to `release.yml` (jobs `get-version` and `build-embarcadero`; the other jobs depend on `get-version`) and the check to `validate-release.py`.
- [ ] Rotation: generate a new PAT in Azure, update the secret, and revoke the old one. Users are not affected.
- [ ] **Revoke the PAT that is hardcoded in the current manual `.ps1`** and retire that script once Part 2 ships.

### Task 1.2: `scripts/mirror-engine.mjs`

Input env: `PKG=@deepseek-ai/dsh`, `SCOPE=@deepseek-ai`, `VERSION`, `TAG=engine-v$VERSION`, `REPO=$GITHUB_REPOSITORY`. Uses the temporary `.npmrc` from Task 1.3.

- [x] Resolve the closure of private dependencies: start from `npm view $PKG@$VERSION --json` and walk `dependencies` + `optionalDependencies` (and `peerDependencies` within the scope) whose name starts with `$SCOPE/`. Resolve each range to an exact version with `npm view name@range version --json`.
- [x] For each private package, run `npm pack name@exact` and extract it to `work/<name>/package`.
- [x] Rewrite every `$SCOPE/*` entry in its dependency maps to `https://github.com/$REPO/releases/download/$TAG/<asset>.tgz` and remove `publishConfig`. Then repack it into `dist/` with `npm pack`.
- [x] Use fixed asset names: main package `dsh.tgz`, dependencies `deepseek-ai-<name>-<version>.tgz`.
- [x] Guard against private packages that look public: for every non-scope dependency, run `npm view name@range version --registry=https://registry.npmjs.org`. Fail the run if it is missing (Azure feeds proxy npmjs as an upstream, so a private unscoped package would otherwise slip through).
- [x] Write `dist/engine-manifest.json`, `dist/SHA256SUMS` and copy `scripts/install-engine.ps1` (Task 2.5) into `dist/`.

Manifest shape:

```json
{
  "schema": 1,
  "package": "@deepseek-ai/dsh",
  "version": "2.0.6",
  "bin": "dsh",
  "port": 3080,
  "tag": "engine-v2.0.6",
  "main": {
    "file": "dsh.tgz",
    "url": "https://github.com/everson-junior/everywhere-code/releases/download/engine-v2.0.6/dsh.tgz",
    "sha256": "<hex>"
  },
  "assets": [
    { "name": "@deepseek-ai/dsh-subprocess-local", "version": "2.0.6", "file": "deepseek-ai-dsh-subprocess-local-2.0.6.tgz", "url": "https://github.com/everson-junior/everywhere-code/releases/download/engine-v2.0.6/deepseek-ai-dsh-subprocess-local-2.0.6.tgz", "sha256": "<hex>" }
  ],
  "allowScripts": "@deepseek-ai/dsh-subprocess-local,koffi,node-pty,protobufjs",
  "engines": { "node": ">=24.22.3" },
  "publishedAt": "2026-12-22T00:00:00Z"
}
```

### Task 1.3: `.github/workflows/publish-engine.yml`

- [x] Implemented in `.github/workflows/publish-engine.yml`. It extends the sketch below with input validation, an immutability check (fails if `engine-v<version>` already exists), a `promote` toggle, and a smoke test through `scripts/install-engine.ps1`.
- [ ] First run: `Actions > Publish Engine > Run workflow`, version `2.0.6`.

Original sketch:

```yaml
name: Publish engine
on:
  workflow_dispatch:
    inputs:
      version: { description: 'Versão de @deepseek-ai/dsh', required: true, default: '2.0.6' }
permissions: { contents: write }
concurrency: publish-engine
env:
  PKG: '@deepseek-ai/dsh'
  SCOPE: '@deepseek-ai'
  REGISTRY: https://pkgs.dev.azure.com/totvstfs/VD-Plataforma/_packaging/npm-artifacts/npm/registry/
  VERSION: ${{ inputs.version }}
  TAG: engine-v${{ inputs.version }}
jobs:
  mirror:
    runs-on: ubuntu-latest
    environment: azure-feed
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-node@v4
        with: { node-version: 24.22.3 }
      - name: Temporary feed auth
        env: { AZURE_PAT: ${{ secrets.AZURE_ARTIFACTS_PAT }} }
        run: |
          echo "::add-mask::$AZURE_PAT"
          R="${REGISTRY#https:}"
          printf '%s\n' "${SCOPE}:registry=${REGISTRY}" "${R}:_authToken=${AZURE_PAT}" \
            "${R%registry/}:_authToken=${AZURE_PAT}" > "$RUNNER_TEMP/.npmrc"
          echo "NPM_CONFIG_USERCONFIG=$RUNNER_TEMP/.npmrc" >> "$GITHUB_ENV"
      - run: node scripts/mirror-engine.mjs
      - if: always()
        run: rm -f "$RUNNER_TEMP/.npmrc"
      - name: Create prerelease
        env: { GH_TOKEN: ${{ github.token }} }
        run: gh release create "$TAG" dist/* --title "Engine $VERSION" --prerelease --latest=false --notes "Mirror of $PKG@$VERSION"

  smoke:
    needs: mirror
    strategy:
      matrix: { os: [windows-latest, ubuntu-latest, macos-latest] }
    runs-on: ${{ matrix.os }}
    steps:
      - uses: actions/setup-node@v4
        with: { node-version: 24.22.3 }
      - name: Install without credentials
        shell: pwsh
        env: { GH_TOKEN: ${{ github.token }} }
        run: |
          gh release download $env:TAG -R $env:GITHUB_REPOSITORY -p dsh.tgz -D eng
          npm install -g ./eng/dsh.tgz --force
          dsh --version

  promote:
    needs: smoke
    runs-on: ubuntu-latest
    env: { GH_TOKEN: ${{ github.token }}, R: ${{ github.repository }} }
    steps:
      - name: Mark version release as stable (without touching releases/latest)
        run: gh release edit "$TAG" -R "$R" --prerelease=false --latest=false
      - name: Update moving pointer engine-current
        run: |
          gh release download "$TAG" -R "$R" -p engine-manifest.json -p install-engine.ps1 -D cur
          gh release delete engine-current -R "$R" --yes --cleanup-tag || true
          gh release create engine-current cur/* -R "$R" --target "$GITHUB_SHA" \
            --title "Engine (current) -> $VERSION" --notes "Pointer to $TAG" --latest=false
```

- [ ] The smoke job runs with no `.npmrc`, which proves that nothing still points to Azure.
- [ ] Only `promote` moves `engine-current`, so users never see a broken version. `releases/latest` (plugins) is never touched.
- [ ] Rollback: rerun the workflow with the previous version, or rerun only `promote` for an older tag.
- [ ] Do not use `paths:` or `push:` triggers on this workflow. It runs only through `workflow_dispatch`, so plugin commits never trigger it.
- [ ] Optional later: trigger automatically from an Azure Pipeline (`repository_dispatch`) when a new version is published to the feed.

---

## Part 2: IDEs (installation side)

### Shared contract (identical in the 4 IDEs)

Manifest URL setting (default): `https://github.com/everson-junior/everywhere-code/releases/download/engine-current/engine-manifest.json`. Optional version pin: `.../releases/download/engine-v<version>/engine-manifest.json`. Never use `releases/latest`, which belongs to the plugins.

**Install / update**
1. Check that `npm` and `node` exist (reuse the existing `findNpmBinary` / `resolveEnhancedEnv` equivalents) and that the Node version satisfies `manifest.engines.node`.
2. Download `engine-manifest.json`. Download `manifest.main.file` into a per-user temp folder and compare its SHA-256 with the manifest. Abort on a mismatch.
3. **Migration:** remove the legacy lines from `~/.npmrc` (same patterns as `Remove-ConfigNpmrc`: `@deepseek-ai:registry=`, `//pkgs.dev.azure.com/totvstfs/VD-Plataforma/_packaging/npm-artifacts/npm/...`, `always-auth=`). This deletes old PATs from disk and prevents an expired token from breaking the install. Log what was removed without printing values.
4. Stop the running engine (existing `stop()`, plus the listener on port 3080 as a fallback).
5. Run `npm install -g <tmp>/dsh.tgz --force`. Append `--allow-scripts=<manifest.allowScripts>` when `npm install --help` mentions `--allow-scripts`.
6. Delete the temp folder. Run `isAvailable()`, then check that `dsh --version` equals `manifest.version`. Set the status and show the message.

**Update check (on startup, non-blocking):** compare the installed `dsh --version` with `manifest.version`. If it is older, offer "Atualizar motor".

**Uninstall:** stop the engine, run `npm uninstall -g @deepseek-ai/dsh`, and run the same `.npmrc` cleanup.

**Install menu options:** "Repositório oficial (recomendado)" (this flow) and "PowerShell (.ps1)" (kept). The "npm" option and the whole public chain (`pnpm`, `@everywhere-harness/ewh`, `everywhere-harness`, the `@deepseek-ai/dsh` fallback, and `--prefix` storage installs) are removed from all 4 IDEs. Error messages that suggest `npm install -g @everywhere-harness/ewh` now point to the release flow or to `install-engine.ps1`.

**Node check:** below `24.22.3`, abort with "Node.js 24.22.3 ou superior é necessário" and a link to nodejs.org. Do not try to install Node automatically.

### Task 2.1: VS Code

**Files:**
- New `vscode/src/engineInstaller.ts`: manifest fetch, SHA-256 (`crypto`), `.npmrc` cleanup, npm argument builder
- Modify `vscode/src/dshManager.ts`: `installHarness` gets a `'release'` mode; new `uninstallHarness()` and `checkEngineUpdate()`
- Modify `vscode/src/extension.ts`: QuickPick options and commands `everywhere.uninstallHarness`, `everywhere.updateHarness`
- Modify `vscode/package.json`: commands and settings `everywhere.engine.baseUrl`, `everywhere.engine.version`
- Modify `vscode/src/chatViewProvider.ts`: the primary button uses the release flow. Replace the copyable `npm install -g @everywhere-harness/ewh` command with the `install-engine.ps1` one-liner from Task 2.5.
- Tests in `vscode/tests/`: hash mismatch aborts, `.npmrc` cleanup keeps unrelated lines, the `--allow-scripts` flag is added conditionally

### Task 2.2: Eclipse

**Files:**
- New `eclipse/src/com/deepseek/everywhere/service/EngineInstaller.java` (`java.net.http.HttpClient`, `MessageDigest`)
- Modify `eclipse/src/com/deepseek/everywhere/service/DshManager.java`: `installHarnessFromRelease()`, `uninstallHarness()`
- Modify `eclipse/src/com/deepseek/everywhere/ui/EverywhereView.java`: third button in the install dialog, plus update and uninstall actions
- [ ] Parse the manifest with the JSON library already available in the target platform. If there is none, read `SHA256SUMS` and the `version` field with a minimal parser.
- [ ] Run `python3 scripts/validate-release.py` and `./eclipse/mvnw.cmd -f eclipse/pom.xml -DskipTests package`

### Task 2.3: IntelliJ

**Files:**
- New `intellij/src/main/kotlin/com/deepseek/everywhere/service/EngineInstaller.kt` (Gson/HttpClient from the platform, run in `Task.Backgroundable`)
- Modify `intellij/src/main/kotlin/com/deepseek/everywhere/service/DshManagerService.kt`
- Modify `intellij/src/main/kotlin/com/deepseek/everywhere/ui/EverywhereToolWindowPanel.kt` (options array and overlay text "Instalando @deepseek-ai/dsh...")
- Modify `intellij/src/main/kotlin/com/deepseek/everywhere/action/Actions.kt` (Update/Uninstall actions)
- [ ] Run `intellij/gradlew.bat -p intellij buildPlugin` with JDK 17

### Task 2.4: Visual Studio 2022

**Files:**
- New `visualstudio/Everywhere/Services/EngineInstaller.cs` (`HttpClient`, `SHA256`, the JSON parser already used by the project)
- Modify `visualstudio/Everywhere/Services/DshManager.cs`: `InstallHarnessFromReleaseAsync`, `UninstallHarnessAsync`
- Modify `visualstudio/Everywhere/ToolWindows/EverywhereToolWindowControl.xaml.cs`: options and progress
- [ ] Build the solution in Release

### Task 2.5: Manual fallback script `scripts/install-engine.ps1` (attached to every engine release and to `engine-current`)

- [x] `install-engine.ps1` (and optionally `install-engine.sh`) follows the shared contract without any PAT. It replaces the current manual script, keeping `-Versao` and `-Desinstalar`. Users with no IDE can run:
  `irm https://github.com/everson-junior/everywhere-code/releases/download/engine-current/install-engine.ps1 | iex`

---

## Part 3: Rollout

1. Phase 1: Part 1 only. Publish `engine-v2.0.6`, then validate manually on Windows, Linux, and macOS with `install-engine.ps1`/`.sh`.
2. Phase 2: VS Code (Task 2.1), then a release of the plugins.
3. Phase 3: Eclipse, IntelliJ, and Visual Studio together (Tasks 2.2 to 2.4). Run `python3 scripts/validate-release.py` before tagging.
4. Phase 4: revoke the old PAT and remove the old manual script from circulation.

## Verification checklist

- [ ] A clean machine with no `~/.npmrc` installs and runs `dsh --version` = manifest version.
- [ ] A machine with the legacy Azure lines in `~/.npmrc` gets them removed, and the install still succeeds.
- [ ] A tampered `dsh.tgz` (hash mismatch) is rejected before `npm install`.
- [ ] The update from an older version stops the engine, upgrades, and restarts.
- [ ] Uninstall removes the global package and frees port 3080.
- [ ] `git grep -i _authToken` and the workflow logs show no token.

## Open items

1. Make sure the Azure PAT used in the secret has only `Packaging (Read)` and an expiry date.
