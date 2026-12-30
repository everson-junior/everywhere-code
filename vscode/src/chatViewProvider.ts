import * as vscode from 'vscode'
import { DshProcessManager } from './dshManager.ts'
import { ExtensionConfig, HarnessInfo } from './types.ts'

/**
 * Folder the IDE has open, passed to the DSH page (contract 2 in UNIFIED.md):
 * the `everywhere.projectPath` setting when set, otherwise the first file workspace folder.
 */
export function resolveIdeFolder(): string | undefined {
  const configured = vscode.workspace.getConfiguration('everywhere').get<string>('projectPath', '')
  if (typeof configured === 'string' && configured.trim() !== '') return configured.trim()
  const folder = (vscode.workspace.workspaceFolders ?? []).find((f) => f.uri.scheme === 'file')
  return folder?.uri.fsPath
}

/** Adds (or replaces) `dsh-ide-folder=<folder>` in the DSH page URL. */
export function withIdeFolder(url: string, folder: string | undefined): string {
  if (!folder) return url
  try {
    const u = new URL(url)
    u.searchParams.set('dsh-ide-folder', folder)
    return u.href
  } catch {
    return url
  }
}

function escapeHtmlAttribute(value: string): string {
  return value
    .replace(/&/g, '&amp;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
}

/** JSON literal that is safe to embed inside an inline <script>. */
function jsonForScript(value: unknown): string {
  return JSON.stringify(value ?? null)
    .replace(/</g, '\\u003c')
    .replace(/>/g, '\\u003e')
    .replace(/&/g, '\\u0026')
    .replace(/\u2028/g, '\\u2028')
    .replace(/\u2029/g, '\\u2029')
}

function originOf(url: string): string {
  try {
    return new URL(url).origin
  } catch {
    return '*'
  }
}

/** Webviews that can show the DSH page; they receive folder changes. */
const ideWebviews = new Set<vscode.Webview>()

/**
 * Sends the current IDE folder to every open DSH page. The webview script relays it to
 * the iframe as `{ type: 'dsh-ide/folder', path }`.
 */
export function notifyIdeFolderChanged(): void {
  const folder = resolveIdeFolder()
  if (!folder) return
  for (const webview of ideWebviews) {
    void webview.postMessage({ type: 'dsh-ide/folder', path: folder }).then(undefined, () => undefined)
  }
}

/**
 * Generates the HTML content for the Webview based on current Harness status.
 */
function getHtmlForStatus(info: HarnessInfo, webview: vscode.Webview, extensionUri: vscode.Uri): string {
  const nonce = getNonce()

  if (info.status === 'running' && info.url) {
    const folder = resolveIdeFolder()
    const frameUrl = withIdeFolder(info.url, folder)
    return `<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8">
  <meta http-equiv="Content-Security-Policy" content="default-src 'none'; frame-src http://127.0.0.1:* http://localhost:* https:; style-src 'unsafe-inline'; script-src 'nonce-${nonce}';">
  <meta name="viewport" content="width=device-width, initial-scale=1.0">
  <style>
    html, body {
      margin: 0;
      padding: 0;
      width: 100%;
      height: 100%;
      overflow: hidden;
      background-color: var(--vscode-editor-background);
    }
    iframe {
      width: 100%;
      height: 100%;
      border: none;
    }
  </style>
</head>
<body>
  <iframe id="dsh-frame" src="${escapeHtmlAttribute(frameUrl)}" allow="clipboard-read; clipboard-write" sandbox="allow-forms allow-modals allow-popups allow-scripts allow-same-origin"></iframe>
  <script nonce="${nonce}">
    const vscode = acquireVsCodeApi();
    const frame = document.getElementById('dsh-frame');
    const frameOrigin = ${jsonForScript(originOf(info.url))};
    let ideFolder = ${jsonForScript(folder ?? null)};
    const sendFolder = () => {
      if (typeof ideFolder === 'string' && frame && frame.contentWindow) {
        frame.contentWindow.postMessage({ type: 'dsh-ide/folder', path: ideFolder }, frameOrigin);
      }
    };
    window.addEventListener('message', (event) => {
      const data = event.data;
      if (frame && event.source === frame.contentWindow) {
        if (data?.type === 'dsh/open-external' && typeof data.url === 'string') vscode.postMessage({ command: 'openExternal', text: data.url });
        if (data?.type === 'dsh/copy' && typeof data.text === 'string') vscode.postMessage({ command: 'copy', text: data.text });
        if (data?.type === 'dsh-ide/ready') sendFolder();
        return;
      }
      // Message from the extension host: relay the IDE folder to the DSH page.
      if (data?.type === 'dsh-ide/folder' && typeof data.path === 'string') {
        ideFolder = data.path;
        sendFolder();
      }
    });
  </script>
</body>
</html>`
  }

  const commonStyles = `
    body {
      display: flex;
      flex-direction: column;
      align-items: center;
      justify-content: center;
      min-height: 100vh;
      margin: 0;
      padding: 24px 16px;
      box-sizing: border-box;
      font-family: var(--vscode-font-family);
      color: var(--vscode-foreground);
      background-color: var(--vscode-sideBar-background);
      text-align: center;
    }
    .card {
      width: 100%;
      max-width: 320px;
      padding: 20px 16px;
      border-radius: 8px;
      background: var(--vscode-editor-background);
      border: 1px solid var(--vscode-widget-border, rgba(128, 128, 128, 0.2));
      box-sizing: border-box;
    }
    h2 {
      margin: 0 0 8px 0;
      font-size: 15px;
      font-weight: 600;
    }
    p {
      margin: 0 0 16px 0;
      font-size: 12px;
      color: var(--vscode-descriptionForeground);
      line-height: 1.4;
    }
    .btn {
      display: inline-flex;
      align-items: center;
      justify-content: center;
      gap: 6px;
      width: 100%;
      padding: 8px 12px;
      margin-top: 8px;
      background-color: var(--vscode-button-background);
      color: var(--vscode-button-foreground);
      border: none;
      border-radius: 4px;
      cursor: pointer;
      font-size: 12px;
      font-weight: 500;
      box-sizing: border-box;
    }
    .btn:hover {
      background-color: var(--vscode-button-hoverBackground);
    }
    .btn.primary {
      background-color: #007acc;
      color: #ffffff;
      font-weight: 600;
    }
    .btn.primary:hover {
      background-color: #0062a3;
    }
    .btn.secondary {
      background-color: var(--vscode-button-secondaryBackground);
      color: var(--vscode-button-secondaryForeground);
    }
    .btn.secondary:hover {
      background-color: var(--vscode-button-secondaryHoverBackground);
    }
    .spinner {
      border: 3px solid rgba(128, 128, 128, 0.2);
      border-top: 3px solid var(--vscode-progressBar-background, #007acc);
      border-radius: 50%;
      width: 28px;
      height: 28px;
      animation: spin 1s linear infinite;
      margin: 16px auto;
    }
    @keyframes spin {
      0% { transform: rotate(0deg); }
      100% { transform: rotate(360deg); }
    }
    .error-box {
      color: var(--vscode-errorForeground);
      background: var(--vscode-inputValidation-errorBackground, rgba(255, 0, 0, 0.1));
      border: 1px solid var(--vscode-inputValidation-errorBorder, #f44336);
      padding: 8px 10px;
      border-radius: 4px;
      font-size: 11px;
      word-break: break-word;
      margin-bottom: 12px;
      text-align: left;
    }
    .install-icon {
      font-size: 36px;
      margin-bottom: 8px;
    }
    .divider {
      display: flex;
      align-items: center;
      text-align: center;
      margin: 16px 0 12px 0;
      color: var(--vscode-descriptionForeground);
      font-size: 10px;
      font-weight: 600;
      letter-spacing: 0.5px;
      width: 100%;
    }
    .divider::before, .divider::after {
      content: '';
      flex: 1;
      border-bottom: 1px solid var(--vscode-widget-border, rgba(128, 128, 128, 0.2));
    }
    .divider:not(:empty)::before {
      margin-right: 8px;
    }
    .divider:not(:empty)::after {
      margin-left: 8px;
    }
    .cmd-box {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 6px;
      background: var(--vscode-textCodeBlock-background, rgba(0, 0, 0, 0.2));
      border: 1px solid var(--vscode-widget-border, rgba(128, 128, 128, 0.25));
      border-radius: 6px;
      padding: 8px 10px;
      margin: 6px 0 12px 0;
      width: 100%;
      box-sizing: border-box;
    }
    .cmd-text {
      font-family: var(--vscode-editor-font-family, monospace);
      font-size: 11px;
      color: var(--vscode-textPreformat-foreground, #4ec9b0);
      user-select: all;
      overflow-x: auto;
      white-space: nowrap;
      text-align: left;
    }
    .copy-btn {
      background: transparent;
      border: 1px solid var(--vscode-button-border, rgba(255, 255, 255, 0.15));
      color: var(--vscode-foreground);
      border-radius: 4px;
      padding: 4px 8px;
      font-size: 11px;
      cursor: pointer;
      display: inline-flex;
      align-items: center;
      gap: 4px;
      flex-shrink: 0;
      transition: background-color 0.15s;
    }
    .copy-btn:hover {
      background: var(--vscode-toolbar-hoverBackground, rgba(255, 255, 255, 0.1));
    }
    .copy-btn.copied {
      color: #89d185;
      border-color: #89d185;
    }
    .note {
      font-size: 11px;
      color: var(--vscode-descriptionForeground);
      margin-top: 4px;
      margin-bottom: 12px;
      text-align: left;
      line-height: 1.4;
    }
  `

  if (info.status === 'installing') {
    return `<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8">
  <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-${nonce}';">
  <meta name="viewport" content="width=device-width, initial-scale=1.0">
  <style>${commonStyles}</style>
</head>
<body>
  <div class="card">
    <h2>Instalando Connect EveryWhere...</h2>
    <div class="spinner"></div>
    <p>Executando o setup do Connect EveryWhere no background. Acompanhe os detalhes no terminal de saída.</p>
    <button class="btn secondary" id="btn-logs">📋 Ver Logs da Instalação</button>
  </div>
  <script nonce="${nonce}">
    const vscode = acquireVsCodeApi();
    document.getElementById('btn-logs').addEventListener('click', () => {
      vscode.postMessage({ command: 'showLogs' });
    });
  </script>
</body>
</html>`
  }

  if (info.status === 'not_installed') {
    const icon = webview.asWebviewUri(vscode.Uri.joinPath(extensionUri, 'assets', 'icon', 'icon.png'))
    return `<!DOCTYPE html>
<html lang="pt-BR">
<head>
  <meta charset="UTF-8">
  <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src ${webview.cspSource}; style-src 'unsafe-inline'; script-src 'nonce-${nonce}';">
  <meta name="viewport" content="width=device-width, initial-scale=1.0">
  <style>${commonStyles}</style>
</head>
<body>
  <div class="card">
    <div class="install-icon"><img src="${icon}" width="64" height="64" alt=""></div>
    <h2>Connect EveryWhere indisponível</h2>
    ${info.error ? `<div class="error-box">${info.error}</div>` : ''}
    <p>Não foi possível verificar a versão de <code>ewh</code> ou <code>dsh</code>. Confira o caminho ou escolha um instalador.</p>

    <button class="btn primary" id="btn-auto-install">
      Instalar com npm ou PowerShell (.ps1)
    </button>

    <div class="divider">OU INSTALAR MANUALMENTE NO TERMINAL</div>

    <div class="cmd-box">
      <span class="cmd-text" id="cmd-to-copy">npm install -g @everywhere-harness/ewh</span>
      <button class="copy-btn" id="btn-copy" title="Copiar comando">
        <span id="copy-label">Copiar</span>
      </button>
    </div>

    <button class="btn secondary" id="btn-check">
      🔄 Já Instalei, Verificar Novamente
    </button>

    <div style="display: flex; gap: 6px; margin-top: 6px; width: 100%;">
      <button class="btn secondary" id="btn-settings" style="flex: 1;">⚙️ Configurações</button>
      <button class="btn secondary" id="btn-logs" style="flex: 1;">📋 Ver Logs</button>
    </div>
  </div>

  <script nonce="${nonce}">
    const vscode = acquireVsCodeApi();

    document.getElementById('btn-auto-install').addEventListener('click', () => {
      vscode.postMessage({ command: 'install' });
    });

    document.getElementById('btn-copy').addEventListener('click', () => {
      const text = 'npm install -g @everywhere-harness/ewh';
      vscode.postMessage({ command: 'copy', text: text });
      const copyBtn = document.getElementById('btn-copy');
      const copyLabel = document.getElementById('copy-label');
      copyBtn.classList.add('copied');
      copyLabel.textContent = 'Copiado!';
      setTimeout(() => {
        copyBtn.classList.remove('copied');
        copyLabel.textContent = 'Copiar';
      }, 2500);
    });

    document.getElementById('btn-check').addEventListener('click', () => {
      vscode.postMessage({ command: 'checkAvailable' });
    });

    document.getElementById('btn-settings').addEventListener('click', () => {
      vscode.postMessage({ command: 'openSettings' });
    });

    document.getElementById('btn-logs').addEventListener('click', () => {
      vscode.postMessage({ command: 'showLogs' });
    });
  </script>
</body>
</html>`
  }

  if (info.status === 'starting') {
    return `<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8">
  <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-${nonce}';">
  <meta name="viewport" content="width=device-width, initial-scale=1.0">
  <style>${commonStyles}</style>
</head>
<body>
  <div class="card">
    <h2>Starting Connect EveryWhere...</h2>
    <div class="spinner"></div>
    <p>Authenticating and loading workspace chat...</p>
    <button class="btn secondary" id="btn-logs">View Logs</button>
  </div>
  <script nonce="${nonce}">
    const vscode = acquireVsCodeApi();
    document.getElementById('btn-logs').addEventListener('click', () => {
      vscode.postMessage({ command: 'showLogs' });
    });
  </script>
</body>
</html>`
  }

  if (info.status === 'error') {
    return `<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8">
  <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-${nonce}';">
  <meta name="viewport" content="width=device-width, initial-scale=1.0">
  <style>${commonStyles}</style>
</head>
<body>
  <div class="card">
    <h2>Harness Startup Failed</h2>
    <div class="error-box">${info.error ?? 'Unknown error occurred'}</div>
    <button class="btn primary" id="btn-restart">🔄 Reiniciar Chat</button>
    <button class="btn secondary" id="btn-stop">🛑 Parar Serviço</button>
    <button class="btn secondary" id="btn-logs">📋 Show Logs</button>
  </div>
  <script nonce="${nonce}">
    const vscode = acquireVsCodeApi();
    document.getElementById('btn-restart').addEventListener('click', () => {
      vscode.postMessage({ command: 'restart' });
    });
    document.getElementById('btn-stop').addEventListener('click', () => {
      vscode.postMessage({ command: 'stop' });
    });
    document.getElementById('btn-logs').addEventListener('click', () => {
      vscode.postMessage({ command: 'showLogs' });
    });
  </script>
</body>
</html>`
  }

  // 'stopped'
  const icon = webview.asWebviewUri(vscode.Uri.joinPath(extensionUri, 'assets', 'icon', 'icon.png'))
  return `<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8">
  <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src ${webview.cspSource}; style-src 'unsafe-inline'; script-src 'nonce-${nonce}';">
  <meta name="viewport" content="width=device-width, initial-scale=1.0">
  <style>${commonStyles}</style>
</head>
<body>
  <div class="card">
    <div class="install-icon"><img src="${icon}" width="64" height="64" alt=""></div>
    <h2>Connect EveryWhere</h2>
    <p>Connect EveryWhere Autonomous AI Agent</p>
    <button class="btn primary" id="btn-start">▶ Iniciar Connect EveryWhere</button>
    <button class="btn secondary" id="btn-open-editor">📑 Open in Editor Tab</button>
    <button class="btn secondary" id="btn-logs">📋 View Logs</button>
  </div>
  <script nonce="${nonce}">
    const vscode = acquireVsCodeApi();
    document.getElementById('btn-start').addEventListener('click', () => {
      vscode.postMessage({ command: 'start' });
    });
    document.getElementById('btn-open-editor').addEventListener('click', () => {
      vscode.postMessage({ command: 'openEditorTab' });
    });
    document.getElementById('btn-logs').addEventListener('click', () => {
      vscode.postMessage({ command: 'showLogs' });
    });
  </script>
</body>
</html>`
}

function getNonce(): string {
  let text = ''
  const possible = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789'
  for (let i = 0; i < 32; i++) {
    text += possible.charAt(Math.floor(Math.random() * possible.length))
  }
  return text
}

/**
 * Webview View Provider for embedding Connect EveryWhere in the sidebar.
 */
export class EveryWhereHarnessViewProvider implements vscode.WebviewViewProvider {
  public static readonly viewType = 'everywhere.harnessView'
  private view?: vscode.WebviewView

  constructor(
    private readonly extensionUri: vscode.Uri,
    private readonly dshManager: DshProcessManager,
    private config: ExtensionConfig,
  ) {
    this.dshManager.onStatusChanged((info) => {
      this.updateWebviewContent(info)
    })
  }

  public updateConfig(newConfig: ExtensionConfig): void {
    this.config = newConfig
  }

  public resolveWebviewView(
    webviewView: vscode.WebviewView,
    _context: vscode.WebviewViewResolveContext,
    _token: vscode.CancellationToken,
  ): void {
    this.view = webviewView
    ideWebviews.add(webviewView.webview)
    webviewView.onDidDispose(() => {
      ideWebviews.delete(webviewView.webview)
      if (this.view === webviewView) this.view = undefined
    })

    webviewView.webview.options = {
      enableScripts: true,
      enableForms: true,
      localResourceRoots: [this.extensionUri],
    }

    webviewView.webview.onDidReceiveMessage(async (data: { command: string; text?: string }) => {
      switch (data.command) {
        case 'start':
          await vscode.commands.executeCommand('everywhere.startHarness')
          break
        case 'install':
          await vscode.commands.executeCommand('everywhere.installHarness')
          break
        case 'checkAvailable':
          await vscode.commands.executeCommand('everywhere.checkHarness')
          break
        case 'copy':
          if (data.text) {
            await vscode.env.clipboard.writeText(data.text)
            vscode.window.showInformationMessage(`Comando copiado: ${data.text}`)
          }
          break
        case 'restart':
          await vscode.commands.executeCommand('everywhere.restartHarness')
          break
        case 'stop':
          await vscode.commands.executeCommand('everywhere.stopHarness')
          break
        case 'openEditorTab':
          await vscode.commands.executeCommand('everywhere.openFullView')
          break
        case 'openSettings':
          vscode.commands.executeCommand('everywhere.openSettings')
          break
        case 'openExternal':
          if (data.text) await vscode.env.openExternal(vscode.Uri.parse(data.text))
          break
        case 'showLogs':
          vscode.commands.executeCommand('everywhere.showLogs')
          break
      }
    })

    // Render initial webview content immediately
    this.updateWebviewContent(this.dshManager.info)

    void this.dshManager.initStatus().then(() => {
      this.updateWebviewContent(this.dshManager.info)
      if (this.config.autoStart && this.dshManager.info.status === 'stopped') {
        this.dshManager.start().catch((err: Error) => {
          vscode.window.showErrorMessage(`Connect EveryWhere: ${err.message}`)
        })
      }
    })
  }

  private updateWebviewContent(info: HarnessInfo): void {
    if (this.view) {
      this.view.webview.html = getHtmlForStatus(info, this.view.webview, this.extensionUri)
    }
  }
}

/**
 * Opens Connect EveryWhere inside a dedicated VS Code Editor Tab.
 */
export function openHarnessInEditorTab(
  context: vscode.ExtensionContext,
  dshManager: DshProcessManager,
): vscode.WebviewPanel {
  const panel = vscode.window.createWebviewPanel(
    'everywhereHarnessEditorTab',
    'Connect EveryWhere',
    vscode.ViewColumn.Active,
    {
      enableScripts: true,
      enableForms: true,
      retainContextWhenHidden: true,
      localResourceRoots: [context.extensionUri],
    },
  )

  const update = (info: HarnessInfo) => {
    panel.webview.html = getHtmlForStatus(info, panel.webview, context.extensionUri)
  }

  panel.webview.onDidReceiveMessage(async (data: { command: string; text?: string }) => {
    switch (data.command) {
      case 'start':
        await vscode.commands.executeCommand('everywhere.startHarness')
        break
      case 'stop':
        await vscode.commands.executeCommand('everywhere.stopHarness')
        break
      case 'restart':
        await vscode.commands.executeCommand('everywhere.restartHarness')
        break
      case 'install':
        await vscode.commands.executeCommand('everywhere.installHarness')
        break
      case 'checkAvailable':
        await vscode.commands.executeCommand('everywhere.checkHarness')
        break
      case 'copy':
        if (data.text) {
          await vscode.env.clipboard.writeText(data.text)
          vscode.window.showInformationMessage(`Comando copiado: ${data.text}`)
        }
        break
      case 'openSettings':
        vscode.commands.executeCommand('everywhere.openSettings')
        break
      case 'openExternal':
        if (data.text) await vscode.env.openExternal(vscode.Uri.parse(data.text))
        break
      case 'showLogs':
        vscode.commands.executeCommand('everywhere.showLogs')
        break
    }
  })

  const sub = dshManager.onStatusChanged(info => update(info))
  ideWebviews.add(panel.webview)
  panel.onDidDispose(() => {
    sub.dispose()
    ideWebviews.delete(panel.webview)
  })

  update(dshManager.info)

  if (dshManager.info.status === 'stopped') {
    dshManager.start().catch((err: Error) => {
      vscode.window.showErrorMessage(`Connect EveryWhere: ${err.message}`)
    })
  }

  return panel
}
