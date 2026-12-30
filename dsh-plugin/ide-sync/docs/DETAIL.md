# IDE workspace sync

When DSH runs inside an IDE panel, this plugin opens the IDE's project folder as the current Workspace. Commands and file edits from the chat then happen in the project the IDE has open, and the IDE shows the changes as soon as they are written.

How the IDE names its folder:

- URL parameter: `?dsh-ide-folder=<absolute path>`, read when the page loads.
- Message from the parent frame: `{ type: 'dsh-ide/folder', path: '<absolute path>' }`, for folder changes without a reload. The page posts `{ type: 'dsh-ide/ready' }` to the parent when it starts listening.
- WebView2 hosts (the Visual Studio extension) send the same messages through `window.chrome.webview` instead of the parent frame.
- JCEF (IntelliJ) and SWT Browser (Eclipse) hosts run `window.__dshIdeSetFolder('<absolute path>')` in the page.

IDE extensions that pass the folder: Connect EveryWhere 1.4.0 for VS Code, Visual Studio, IntelliJ and Eclipse, built from `connect-everywhere/` (see `connect-everywhere/UNIFIED.md`). The same extension includes Live Coding. The older scripts in `vscode/` and `visualstudio/` here patched the 1.3.4 releases and are no longer needed.

On each folder, the plugin registers it as a Workspace if it is not one yet, then opens that Workspace's most recently updated conversation, or a new Session when it has none. Pages opened without the parameter (the Desktop window, a plain browser tab) are not affected.

Limits: one folder per page; the IDE must pass a local absolute path that the DSH Host can read.
