// IDE workspace sync (Client).
//
// An IDE that embeds the DSH page names its project folder in one of two ways:
//   - the page URL carries `?dsh-ide-folder=<absolute path>` (read once at load);
//   - the parent frame posts `{ type: 'dsh-ide/folder', path: '<absolute path>' }`
//     (for later folder changes without reloading the page); a WebView2 host
//     (Visual Studio) posts the same message through `window.chrome.webview`.
// The folder is registered as a Workspace when needed (idempotent on the Host), and the
// most recently updated conversation of that Workspace is opened; a Workspace without
// conversations opens a new Session. The page then works in the IDE's folder, so every
// file the agent writes lands in the project open in the IDE.
window.__ModuleLoader__.load({
  id: '@local/dsh-ide-sync',
  factory() {
    const PARAM = 'dsh-ide-folder'
    const FOLDER_MESSAGE = 'dsh-ide/folder'
    const READY_MESSAGE = 'dsh-ide/ready'

    const isWindowsPath = p => /^[a-zA-Z]:[\\/]/u.test(p) || p.startsWith('\\\\')
    const isAbsolute = p => isWindowsPath(p) || p.startsWith('/')

    /** Comparison key: Windows paths are case-insensitive and use either separator. */
    function pathKey(path) {
      let p = String(path).trim()
      if (isWindowsPath(p)) {
        p = p.replace(/\//gu, '\\').replace(/\\+$/u, '')
        if (/^[a-zA-Z]:$/u.test(p)) p += '\\'
        return p.toLowerCase()
      }
      return p.replace(/\/+$/u, '') || '/'
    }

    return {
      inject: ['workspaces', 'sessions', 'uiWorkspace', 'layout'],
      apply(ctx) {
        let disposed = false
        let applied // pathKey of the folder last opened
        let ticket = 0

        /** Resolve once `store` reports phase 'ready'. */
        const ready = store => new Promise((resolve, reject) => {
          if (store.getSnapshot().phase === 'ready') return resolve()
          const off = store.subscribe(() => {
            if (disposed) { off(); reject(new Error('disposed')); return }
            if (store.getSnapshot().phase === 'ready') { off(); resolve() }
          })
        })

        async function sync(folder) {
          if (typeof folder !== 'string' || !isAbsolute(folder.trim())) return
          folder = folder.trim()
          const key = pathKey(folder)
          if (key === applied) return
          applied = key
          const mine = ++ticket
          try {
            await ready(ctx.workspaces.list)
            await ready(ctx.sessions.list)
            if (disposed || mine !== ticket) return
            // Supersede the page's own startup restoration and any pending navigation.
            const navigation = ctx.layout.beginNavigation()
            let workspace = ctx.workspaces.list.getSnapshot().items.find(w => pathKey(w.path) === key)
            if (!workspace) workspace = await ctx.workspaces.create({ path: folder })
            if (disposed || mine !== ticket || navigation.aborted) return

            const { archivedSessionIds } = ctx.workspaces.list.getSnapshot()
            const sessions = ctx.sessions.list.getSnapshot()
            const root = pathKey(workspace.path)
            let latest
            for (const id of workspace.sessionIds) {
              const s = sessions.byId[id]
              if (!s || s.blank || s.origin === 'subagent' || archivedSessionIds.includes(id)) continue
              if (s.cwd && pathKey(s.cwd) !== root) continue
              if (!latest || s.updatedAt > latest.updatedAt) latest = s
            }
            if (latest) ctx.uiWorkspace.openSession(latest.id)
            else await ctx.uiWorkspace.openWorkspace(workspace.workspaceId)
          } catch (error) {
            if (disposed) return
            if (mine === ticket) applied = undefined // allow a retry for the same folder
            console.warn('[dsh-ide-sync] could not open the IDE folder', folder, error)
          }
        }

        ctx.effect(() => {
          const embedded = window.parent !== window
          const onMessage = (event) => {
            if (!embedded || event.source !== window.parent) return
            const data = event.data
            if (data && data.type === FOLDER_MESSAGE) void sync(data.path)
          }
          window.addEventListener('message', onMessage)
          // WebView2 hosts (the Visual Studio extension) talk through window.chrome.webview;
          // only the native host can post there.
          const webview = window.chrome && window.chrome.webview
          const onHostMessage = (event) => {
            const data = event.data
            if (data && data.type === FOLDER_MESSAGE) void sync(data.path)
          }
          if (webview) webview.addEventListener('message', onHostMessage)
          // JCEF (IntelliJ) and SWT Browser (Eclipse) hosts have no parent frame or WebView2
          // channel; they run `window.__dshIdeSetFolder(path)` in the page instead.
          window.__dshIdeSetFolder = (path) => { void sync(path) }
          const initial = new URLSearchParams(window.location.search).get(PARAM)
          if (initial) void sync(initial)
          if (embedded) {
            try { window.parent.postMessage({ type: READY_MESSAGE }, '*') } catch {}
          }
          if (webview) {
            try { webview.postMessage({ type: READY_MESSAGE }) } catch {}
          }
          return () => {
            disposed = true
            if (window.__dshIdeSetFolder) delete window.__dshIdeSetFolder
            window.removeEventListener('message', onMessage)
            if (webview) webview.removeEventListener('message', onHostMessage)
          }
        }, 'dsh-ide-sync: follow the IDE folder')
      },
    }
  },
})
