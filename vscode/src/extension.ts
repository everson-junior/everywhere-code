import * as vscode from 'vscode'
import { realpathSync, statSync } from 'node:fs'
import { homedir } from 'node:os'
import { extname, isAbsolute, relative, sep } from 'node:path'
import { EveryWhereHarnessViewProvider, notifyIdeFolderChanged, openHarnessInEditorTab } from './chatViewProvider.ts'
import { DshProcessManager, loadLastSession } from './dshManager.ts'
import * as liveCoding from './liveCoding/extension.js'
import { ExtensionConfig, HarnessInfo } from './types.ts'

/**
 * Resolve runtime configuration combining VS Code settings and environment variables.
 */
function resolveConfig(): ExtensionConfig {
  const wsConfig = vscode.workspace.getConfiguration('everywhere')
  const apiKeySetting = wsConfig.get<string>('apiKey', '')
  const envApiKey = process.env.EVERYWHERE_API_KEY ?? process.env.DEEPSEEK_API_KEY ?? ''

  const baseUrlSetting = wsConfig.get<string>('baseUrl', 'https://api.deepseek.com')
  const envBaseUrl = process.env.EVERYWHERE_BASE_URL ?? process.env.DEEPSEEK_BASE_URL ?? ''

  return {
    dshPath: wsConfig.get<string>('dshPath', ''),
    projectPath: wsConfig.get<string>('projectPath', ''),
    port: wsConfig.get<number>('port', 0),
    profile: wsConfig.get<string>('profile', 'web'),
    autoStart: wsConfig.get<boolean>('autoStart', true),
    apiKey: apiKeySetting || envApiKey,
    baseUrl: envBaseUrl || baseUrlSetting,
  }
}

/**
 * Update the Status Bar item according to the Harness state.
 */
function updateStatusBar(item: vscode.StatusBarItem, info: HarnessInfo): void {
  switch (info.status) {
    case 'running':
      item.text = '$(hubot) Connect EveryWhere: Active'
      item.tooltip = 'Connect EveryWhere is active.\nClick to focus chat.'
      item.command = 'everywhere.focusHarness'
      item.backgroundColor = undefined
      break
    case 'starting':
      item.text = '$(sync~spin) EveryWhere: Starting...'
      item.tooltip = 'Connect EveryWhere is starting...'
      item.command = 'everywhere.showLogs'
      item.backgroundColor = undefined
      break
    case 'installing':
      item.text = '$(sync~spin) EveryWhere: Installing...'
      item.tooltip = 'Installing Connect EveryWhere...'
      item.command = 'everywhere.showLogs'
      item.backgroundColor = undefined
      break
    case 'not_installed':
      item.text = '$(cloud-download) EveryWhere: Not Installed'
      item.tooltip = 'Connect EveryWhere is not installed.\nClick to install.'
      item.command = 'everywhere.installHarness'
      item.backgroundColor = new vscode.ThemeColor('statusBarItem.warningBackground')
      break
    case 'error':
      item.text = '$(error) EveryWhere: Error'
      item.tooltip = `Connect EveryWhere error: ${info.error ?? 'Unknown'}\nClick to view logs.`
      item.command = 'everywhere.showLogs'
      item.backgroundColor = new vscode.ThemeColor('statusBarItem.errorBackground')
      break
    case 'stopped':
    default:
      item.text = '$(circle-slash) EveryWhere: Stopped'
      item.tooltip = 'Connect EveryWhere is stopped.\nClick to start.'
      item.command = 'everywhere.startHarness'
      item.backgroundColor = undefined
      break
  }
}

let dshManagerInstance: DshProcessManager | null = null
let liveCodingStarted = false

/**
 * Starts Live Coding (embedded mode) and hands it the DSH address and token whenever
 * Connect EveryWhere has DSH running, so it never has to ask the user for the link.
 */
function startLiveCoding(
  context: vscode.ExtensionContext,
  dshManager: DshProcessManager,
  outputChannel: vscode.OutputChannel,
): void {
  try {
    liveCoding.activate(context, { embedded: true })
    liveCodingStarted = true
  } catch (error: unknown) {
    const message = error instanceof Error ? error.message : String(error)
    outputChannel.appendLine(`[Connect EveryWhere] Live Coding failed to start: ${message}`)
    return
  }

  let lastPort: number | undefined
  const onInfo = (info: HarnessInfo) => {
    if (info.status !== 'running' || !info.port) {
      lastPort = undefined
      return
    }
    if (info.port === lastPort) return
    lastPort = info.port
    const saved = loadLastSession(context.globalStorageUri.fsPath)
    const token = saved && saved.port === info.port && saved.token ? saved.token : undefined
    liveCoding.useDshSession({ baseUrl: `http://127.0.0.1:${info.port}`, token }).catch((error: unknown) => {
      const message = error instanceof Error ? error.message : String(error)
      outputChannel.appendLine(`[Connect EveryWhere] Live Coding sync failed: ${message}`)
    })
  }
  context.subscriptions.push(dshManager.onStatusChanged(onInfo))
  onInfo(dshManager.info)
}

const RELOAD_PROMPTED_VERSION_KEY = 'everywhere.reloadPromptedVersion'

/**
 * Offers VS Code's Reload Window action once for each installed extension version.
 * This is especially important after installing a VSIX, because the extension host
 * may not fully expose the contributed sidebar until the window is reloaded.
 */
async function offerReloadAfterInstall(context: vscode.ExtensionContext): Promise<void> {
  const currentVersion = String(context.extension.packageJSON.version ?? 'unknown')
  const promptedVersion = context.globalState.get<string>(RELOAD_PROMPTED_VERSION_KEY)
  if (promptedVersion === currentVersion) return

  // Persist before showing the action so a reload cannot cause a notification loop.
  await context.globalState.update(RELOAD_PROMPTED_VERSION_KEY, currentVersion)
  const action = await vscode.window.showInformationMessage(
    'Connect EveryWhere foi instalado ou atualizado. Recarregue a janela para concluir o carregamento da extensão.',
    'Reload Window',
  )
  if (action === 'Reload Window') {
    await vscode.commands.executeCommand('workbench.action.reloadWindow')
  }
}

/**
 * Extension activation entrypoint.
 */
export function activate(context: vscode.ExtensionContext): void {
  let currentConfig = resolveConfig()

  const outputChannel = vscode.window.createOutputChannel('Connect EveryWhere')
  context.subscriptions.push(outputChannel)

  void offerReloadAfterInstall(context).catch((error: unknown) => {
    const message = error instanceof Error ? error.message : String(error)
    outputChannel.appendLine(`[Connect EveryWhere] Could not offer Reload Window: ${message}`)
  })

  const dshManager = new DshProcessManager(
    currentConfig,
    outputChannel,
    context.globalStorageUri.fsPath,
  )
  dshManagerInstance = dshManager
  context.subscriptions.push({
    dispose: () => {
      dshManager.dispose()
    },
  })

  startLiveCoding(context, dshManager, outputChannel)

  // Status Bar item
  const statusBarItem = vscode.window.createStatusBarItem(vscode.StatusBarAlignment.Right, 100)
  context.subscriptions.push(statusBarItem)
  updateStatusBar(statusBarItem, dshManager.info)
  statusBarItem.show()

  const updateContextState = (info: HarnessInfo) => {
    updateStatusBar(statusBarItem, info)
    vscode.commands.executeCommand('setContext', 'everywhere.isRunning', info.status === 'running')
  }

  dshManager.onStatusChanged((info) => {
    updateContextState(info)
  })

  updateContextState(dshManager.info)

  // Register Webview View Provider for the sidebar chat
  const harnessViewProvider = new EveryWhereHarnessViewProvider(
    context.extensionUri,
    dshManager,
    currentConfig,
  )

  context.subscriptions.push(
    vscode.window.registerWebviewViewProvider(
      EveryWhereHarnessViewProvider.viewType,
      harnessViewProvider,
      {
        webviewOptions: { retainContextWhenHidden: true },
      },
    ),
  )

  // Listen to configuration changes
  context.subscriptions.push(
    vscode.workspace.onDidChangeConfiguration((e) => {
      if (e.affectsConfiguration('everywhere')) {
        currentConfig = resolveConfig()
        dshManager.updateConfig(currentConfig)
        harnessViewProvider.updateConfig(currentConfig)
      }
      if (e.affectsConfiguration('everywhere.projectPath')) {
        notifyIdeFolderChanged()
      }
    }),
    vscode.workspace.onDidChangeWorkspaceFolders(() => {
      notifyIdeFolderChanged()
    }),
  )

  // Register user commands
  context.subscriptions.push(
    vscode.commands.registerCommand('everywhere.startHarness', async () => {
      try {
        await vscode.commands.executeCommand('everywhere.harnessView.focus')
        await vscode.window.withProgress(
          {
            location: vscode.ProgressLocation.Notification,
            title: 'Starting Connect EveryWhere...',
            cancellable: false,
          },
          async () => {
            await dshManager.start()
          },
        )
        await vscode.commands.executeCommand('everywhere.harnessView.focus')
      } catch (err: unknown) {
        const msg = err instanceof Error ? err.message : String(err)
        if (msg.includes('exited with code 1')) {
          try {
            const existing = await dshManager.findRunningDsh()
            if (existing) {
              await dshManager.attachToRunningService(existing)
              await vscode.commands.executeCommand('everywhere.harnessView.focus')
              return
            }
            outputChannel.appendLine('[Connect EveryWhere] Handling exit code 1 fallback: stopping service and retrying...')
            await dshManager.stop()
            await new Promise((r) => setTimeout(r, 1000))
            await dshManager.start()
            await vscode.commands.executeCommand('everywhere.harnessView.focus')
            return
          } catch (retryErr: unknown) {
            const retryMsg = retryErr instanceof Error ? retryErr.message : String(retryErr)
            vscode.window.showErrorMessage(`Failed to start Connect EveryWhere: ${retryMsg}`, 'Show Logs').then((action) => {
              if (action === 'Show Logs') {
                outputChannel.show(true)
              }
            })
            return
          }
        }
        vscode.window.showErrorMessage(`Failed to start Connect EveryWhere: ${msg}`, 'Show Logs').then((action) => {
          if (action === 'Show Logs') {
            outputChannel.show(true)
          }
        })
      }
    }),

    vscode.commands.registerCommand('everywhere.stopHarness', async () => {
      await dshManager.stop()
      vscode.window.showInformationMessage('Connect EveryWhere stopped.')
    }),

    vscode.commands.registerCommand('everywhere.debugHarness', async () => {
      const selected = await vscode.window.showOpenDialog({
        canSelectFiles: false,
        canSelectFolders: true,
        canSelectMany: false,
        openLabel: 'Use Project for Debug',
        title: 'Select the project directory for Connect EveryWhere',
      })
      const project = selected?.[0]
      if (!project) return

      await vscode.workspace.getConfiguration('everywhere').update(
        'projectPath',
        project.fsPath,
        vscode.ConfigurationTarget.Workspace,
      )
      await dshManager.stop()
      try {
        await dshManager.startFromWorkspaceSource(project.fsPath)
        await vscode.commands.executeCommand('everywhere.harnessView.focus')
      } catch (err: unknown) {
        const msg = err instanceof Error ? err.message : String(err)
        vscode.window.showErrorMessage(`Failed to start Connect EveryWhere in debug project: ${msg}`)
      }
    }),

    vscode.commands.registerCommand('everywhere.restartHarness', async () => {
      try {
        await vscode.window.withProgress(
          {
            location: vscode.ProgressLocation.Notification,
            title: 'Restarting Connect EveryWhere...',
            cancellable: false,
          },
          async () => {
            await dshManager.restart()
          },
        )
        await vscode.commands.executeCommand('everywhere.harnessView.focus')
      } catch (err: unknown) {
        const msg = err instanceof Error ? err.message : String(err)
        vscode.window.showErrorMessage(`Failed to restart Connect EveryWhere: ${msg}`, 'Show Logs').then((action) => {
          if (action === 'Show Logs') {
            outputChannel.show(true)
          }
        })
      }
    }),

    vscode.commands.registerCommand('everywhere.openFullView', () => {
      openHarnessInEditorTab(context, dshManager)
    }),

    vscode.commands.registerCommand('everywhere.focusHarness', async () => {
      await vscode.commands.executeCommand('everywhere.harnessView.focus')
    }),

    vscode.commands.registerCommand('everywhere.moveToRightSidebar', async () => {
      // 1. Open/reveal the Secondary Side Bar on the right
      try {
        await vscode.commands.executeCommand('workbench.action.focusAuxiliaryBar')
      } catch {
        // Ignore
      }

      // 2. Guide the user cleanly without triggering VS Code's modal error
      vscode.window.showInformationMessage(
        'A barra direita foi aberta! Para fixar o chat nela: clique com o botão direito no título "Connect EveryWhere" e selecione "Mover para a Barra Lateral Secundária" (ou simplesmente arraste o ícone do polvo para lá).',
      )
    }),

    vscode.commands.registerCommand('everywhere.openInBrowser', async () => {
      if (dshManager.info.status === 'running' && dshManager.info.url) {
        await vscode.env.openExternal(vscode.Uri.parse(dshManager.info.url))
      } else {
        const start = await vscode.window.showInformationMessage(
          'Connect EveryWhere is not currently running.',
          'Start Harness',
        )
        if (start === 'Start Harness') {
          try {
            const url = await dshManager.start()
            await vscode.env.openExternal(vscode.Uri.parse(url))
          } catch (err: unknown) {
            const msg = err instanceof Error ? err.message : String(err)
            vscode.window.showErrorMessage(`Failed to start Connect EveryWhere: ${msg}`)
          }
        }
      }
    }),

    vscode.commands.registerCommand('everywhere.showLogs', () => {
      outputChannel.show(true)
    }),

    vscode.commands.registerCommand('everywhere.installHarness', async () => {
      try {
        const method = await vscode.window.showQuickPick(['npm', 'PowerShell (.ps1)'], { title: 'Instalar Connect EveryWhere' })
        if (!method) return
        if (method === 'npm') return await dshManager.installHarness()
        const home = realpathSync(homedir())
        const selected = await vscode.window.showOpenDialog({
          defaultUri: vscode.Uri.file(home), filters: { PowerShell: ['ps1'] }, canSelectMany: false,
        })
        if (!selected?.length) return
        const script = realpathSync(selected[0].fsPath)
        const local = relative(home, script)
        if (isAbsolute(local) || local.split(sep)[0] === '..' || extname(script).toLowerCase() !== '.ps1' || !statSync(script).isFile()) {
          throw new Error('Selecione um arquivo .ps1 dentro da pasta do usuário.')
        }
        const confirmed = await vscode.window.showWarningMessage(`Executar este script com seus privilégios?\n${script}`, { modal: true }, 'Executar')
        if (confirmed) await dshManager.installHarness(script)
      } catch (err: unknown) {
        const msg = err instanceof Error ? err.message : String(err)
        vscode.window.showErrorMessage(`Falha na instalação do Connect EveryWhere: ${msg}`)
      }
    }),

    vscode.commands.registerCommand('everywhere.checkHarness', async () => {
      await vscode.window.withProgress(
        {
          location: vscode.ProgressLocation.Notification,
          title: 'Verificando instalação do Connect EveryWhere...',
          cancellable: false,
        },
        async () => {
          await dshManager.initStatus()
        },
      )
      if (dshManager.info.status === 'not_installed') {
        vscode.window.showWarningMessage(
          'Connect EveryWhere (dsh) não foi encontrado no sistema.',
          'Instalar Automaticamente',
        ).then((choice) => {
          if (choice === 'Instalar Automaticamente') {
            vscode.commands.executeCommand('everywhere.installHarness')
          }
        })
      } else {
        vscode.window.showInformationMessage('Connect EveryWhere está pronto e disponível!')
      }
    }),

    vscode.commands.registerCommand('everywhere.openSettings', () => {
      vscode.commands.executeCommand('workbench.action.openSettings', 'everywhere')
    }),
  )
}

/**
 * Extension deactivation hook.
 */
export function deactivate(): void {
  if (liveCodingStarted) {
    liveCoding.deactivate()
    liveCodingStarted = false
  }
  if (dshManagerInstance) {
    dshManagerInstance.dispose()
    dshManagerInstance = null
  }
}
