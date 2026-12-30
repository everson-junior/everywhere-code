# Connect EveryWhere (unified build)

One extension per IDE, named **Connect EveryWhere**, that does three things:

1. **DSH integration**: the upstream Connect EveryWhere behavior (starts/stops `ewh`/`dsh`, embeds the DSH web page in a tool window). Unchanged.
2. **IDE folder as DSH Workspace** (formerly the dsh-ide-sync patch): the extension tells the DSH page which folder the IDE has open. The DSH plugin `@local/dsh-ide-sync` (installed in the DSH profile, source in `dsh-plugin/ide-sync`) then registers that folder as a Workspace and opens its latest conversation.
3. **Live Coding** (formerly the separate "Live Coding Reveal" VS Code extension): when a file inside the IDE's project changes on disk from outside the editor (the DSH agent, scripts, git), the IDE opens the file and reveals the changed text with a typing animation.

Base: upstream `everson-junior/everywhere-code` at `64d0354` (v1.3.4 + engine revert), branch `connect-everywhere-unified`.
Unified version: **1.4.0** in every IDE (Visual Studio uses `1.4.0.0`, Eclipse `1.4.0.qualifier`).
Artifacts go to `dist/` at this folder's root.

## Contract 2: passing the folder to the DSH page

The folder is the project root the IDE has open (VS Code: `everywhere.projectPath` setting or first workspace folder; Visual Studio: solution folder or Open Folder; IntelliJ: `project.basePath`; Eclipse: the folder DshManager already uses as working directory, i.e. `resolveWorkspaceDirectory()`). Absolute local path.

- On every navigation to the DSH page, add the URL query parameter `dsh-ide-folder=<url-encoded absolute path>` (replace an existing one).
- When the folder changes without a reload:
  - iframe hosts (VS Code): `iframe.contentWindow.postMessage({ type: 'dsh-ide/folder', path }, '*')`.
  - WebView2 hosts (Visual Studio): `CoreWebView2.PostWebMessageAsJson({"type":"dsh-ide/folder","path":...})`.
  - JCEF (IntelliJ) and SWT Browser (Eclipse): run JavaScript `window.__dshIdeSetFolder && window.__dshIdeSetFolder(<JSON string path>)`, or reload with the new URL parameter.
- The page posts `{ type: 'dsh-ide/ready' }` to iframe parents and WebView2 hosts when it starts listening; reply with the folder.

## Contract 3: Live Coding behavior (reference: `vscode/src/liveCoding/`)

Ported from the VS Code implementation. Every IDE must implement the same behavior with native APIs:

- **Baseline cache**: on startup and when the project folder changes, read up to 5000 text files under the project (skip excluded folders, files > `maxFileSizeKB`, and binary files, i.e. a NUL byte in the first 8000 bytes). Key = absolute path, value = last known text.
- **Watch** the project folder recursively for create/change/delete. Debounce 150 ms per file. Deleted files leave the cache.
- **Ignore own saves**: a file saved from the IDE editor within the last 2000 ms only updates the cache.
- **On external change**: new text = file on disk. Old text = cache (or `""` if the file was created and `animateNewFiles`). Update the cache. Skip if equal. If the same file is already queued, update its new text; if it is animating, cancel that animation.
- **Queue**: one animation at a time; speed multiplier = 1 + queue length.
- **Animation**: open the file in the editor without stealing focus (`preserveFocus`), wait until the editor buffer reflects the disk content (up to 2 s; most IDEs need an explicit reload/refresh). If the open document has unsaved changes, do not touch it (show a short status message). If there is no baseline, just open the file.
  - Compute edits with the line diff (LCS, prefix/suffix trim, max 4,000,000 cells, then character-level trim per hunk). Port `vscode/src/liveCoding/diff.js` exactly; unit-test the port with the same cases as `diff.test.js`.
  - Duration = min(totalChars / charsPerSecond * 1000, maxDurationPerFileMs) / speedup. Tick every 25 ms.
  - The buffer is never modified. Each tick: the not-yet-revealed part of each edit is hidden (text invisible: foreground transparent or same as background), the revealed part gets the "inserted text" background, changed lines get a whole-line "inserted line" background, and a cursor marker is shown at the reveal position. Follow the cursor (scroll into view) when `followCursor`.
  - Removed text: a marker at the edit start reading `− N linhas removidas` / `− 1 linha removida` / `− trecho removido` (where the IDE supports end-of-line hints; otherwise a red/strikethrough-colored marker or gutter mark).
  - Cancel if the user edits the document or closes the editor. A skip command reveals everything at once.
  - After the animation, keep the highlight for `highlightDurationMs` (0 if cancelled), then remove all markers.
- **Status/commands**: toggle on/off (persisted setting), skip current animation, rebuild cache. A status bar item where the IDE has one.
- **Settings** (same names/defaults, under each IDE's own settings store): `enabled=true`, `charsPerSecond=600`, `maxDurationPerFileMs=5000`, `highlightDurationMs=3000`, `followCursor=true`, `preserveFocus=true`, `animateNewFiles=true`, `maxFileSizeKB=512`, `exclude=[node_modules, .git, dist, out, build, .next, .nuxt, coverage, target, bin, obj, .venv, venv, __pycache__, .vscode-test, .gradle, .idea, .vs, .metadata]` (a path is excluded when any segment relative to the project root is in the list).
- User-visible strings in Portuguese (pt-BR), like the original.
