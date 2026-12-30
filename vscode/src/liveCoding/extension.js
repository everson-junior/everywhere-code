'use strict';

const vscode = require('vscode');
const { computeEdits } = require('./diff');
const { DshClient, DshError, parseLaunchInput } = require('./dsh');

const CACHE_FILE_LIMIT = 5000;
const DEBOUNCE_MS = 150;
const SELF_SAVE_WINDOW_MS = 2000;
const TICK_MS = 25;

/** Último conteúdo conhecido de cada arquivo (uri -> texto). É a base do diff. */
const cache = new Map();
/** Arquivos salvos pelo próprio VS Code há pouco tempo (uri -> timestamp). */
const recentlySaved = new Map();
/** Debounce de eventos do watcher (uri -> { timer, created }). */
const pendingEvents = new Map();
/** Fila de animações: { uri, oldText, newText }. */
const queue = [];
/** Animação em andamento: { uri, cancel(), skip() }. */
let running = null;

let enabled = true;
let statusItem;

function cfg() {
  return vscode.workspace.getConfiguration('liveCoding');
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

// ---------------------------------------------------------------------------
// Leitura e filtro de arquivos
// ---------------------------------------------------------------------------

function isExcluded(uri) {
  if (uri.scheme !== 'file') return true;
  const folder = vscode.workspace.getWorkspaceFolder(uri);
  if (!folder) return true;
  const rel = vscode.workspace.asRelativePath(uri, false);
  const excluded = new Set(cfg().get('exclude', []));
  return rel.split(/[\\/]/).some((segment) => excluded.has(segment));
}

/** Lê um arquivo de texto. Retorna undefined para pastas, binários ou arquivos grandes demais. */
async function readText(uri) {
  try {
    const stat = await vscode.workspace.fs.stat(uri);
    if (!(stat.type & vscode.FileType.File)) return undefined;
    if (stat.size > cfg().get('maxFileSizeKB', 512) * 1024) return undefined;
    const bytes = await vscode.workspace.fs.readFile(uri);
    const probe = Math.min(bytes.length, 8000);
    for (let i = 0; i < probe; i++) if (bytes[i] === 0) return undefined;
    return new TextDecoder('utf-8').decode(bytes);
  } catch {
    return undefined;
  }
}

async function rebuildCache() {
  cache.clear();
  const names = cfg().get('exclude', []);
  const exclude = names.length ? `**/{${names.join(',')}}/**` : undefined;
  const files = await vscode.workspace.findFiles('**/*', exclude, CACHE_FILE_LIMIT);
  for (const uri of files) {
    const key = uri.toString();
    if (cache.has(key)) continue; // pode ter sido atualizado por um evento durante a carga
    const text = await readText(uri);
    if (text !== undefined && !cache.has(key)) cache.set(key, text);
  }
}

// ---------------------------------------------------------------------------
// Eventos do sistema de arquivos
// ---------------------------------------------------------------------------

function onFsEvent(uri, created) {
  if (!enabled || isExcluded(uri)) return;
  const key = uri.toString();
  const pending = pendingEvents.get(key);
  if (pending) clearTimeout(pending.timer);
  const wasCreated = created || (pending ? pending.created : false);
  const timer = setTimeout(() => {
    pendingEvents.delete(key);
    handleChange(uri, wasCreated).catch((err) => console.error('[live-coding]', err));
  }, DEBOUNCE_MS);
  pendingEvents.set(key, { timer, created: wasCreated });
}

async function handleChange(uri, created) {
  const key = uri.toString();
  const newText = await readText(uri);
  if (newText === undefined) return;

  const savedAt = recentlySaved.get(key);
  if (savedAt && Date.now() - savedAt < SELF_SAVE_WINDOW_MS) {
    // Alteração feita pelo próprio usuário no VS Code: só atualiza a base.
    cache.set(key, newText);
    return;
  }

  let oldText = cache.get(key);
  if (oldText === undefined && created && cfg().get('animateNewFiles', true)) oldText = '';
  cache.set(key, newText);
  if (oldText === newText) return;

  // Junta com uma animação ainda na fila para o mesmo arquivo.
  const queued = queue.find((job) => job.uri.toString() === key);
  if (queued) {
    queued.newText = newText;
    return;
  }
  if (running && running.uri.toString() === key) running.cancel();

  queue.push({ uri, oldText, newText });
  pump();
}

async function pump() {
  if (running) return;
  const job = queue.shift();
  if (!job) return;
  running = { uri: job.uri, cancel() {}, skip() {} };
  try {
    await animate(job, running);
  } catch (err) {
    console.error('[live-coding]', err);
  } finally {
    running = null;
    updateStatus();
    pump();
  }
}

// ---------------------------------------------------------------------------
// Animação
// ---------------------------------------------------------------------------

function createDecorationTypes() {
  return {
    hidden: vscode.window.createTextEditorDecorationType({
      opacity: '0',
      color: 'transparent',
    }),
    typed: vscode.window.createTextEditorDecorationType({
      backgroundColor: new vscode.ThemeColor('diffEditor.insertedTextBackground'),
    }),
    lines: vscode.window.createTextEditorDecorationType({
      isWholeLine: true,
      backgroundColor: new vscode.ThemeColor('diffEditor.insertedLineBackground'),
      overviewRulerColor: new vscode.ThemeColor('editorOverviewRuler.addedForeground'),
      overviewRulerLane: vscode.OverviewRulerLane.Left,
    }),
    cursor: vscode.window.createTextEditorDecorationType({
      before: {
        contentText: '▌',
        color: new vscode.ThemeColor('editorCursor.foreground'),
      },
    }),
    removed: vscode.window.createTextEditorDecorationType({
      after: {
        color: new vscode.ThemeColor('editorError.foreground'),
        fontStyle: 'italic',
        margin: '0 0 0 2em',
      },
      overviewRulerColor: new vscode.ThemeColor('editorOverviewRuler.deletedForeground'),
      overviewRulerLane: vscode.OverviewRulerLane.Left,
    }),
  };
}

/** Espera o VS Code recarregar o documento com o conteúdo novo do disco. */
async function waitForText(doc, expected, timeoutMs) {
  const deadline = Date.now() + timeoutMs;
  while (doc.getText() !== expected && Date.now() < deadline) await sleep(50);
  return doc.getText() === expected;
}

async function animate(job, handle) {
  const c = cfg();
  const doc = await vscode.workspace.openTextDocument(job.uri);
  if (doc.isDirty) {
    // O usuário tem alterações não salvas: não mexe no editor dele.
    vscode.window.setStatusBarMessage(`$(warning) Live Coding: ${shortName(job.uri)} tem alterações não salvas`, 4000);
    return;
  }

  const editor = await vscode.window.showTextDocument(doc, {
    preview: c.get('openInPreview', false),
    preserveFocus: c.get('preserveFocus', true),
  });

  // Sem base conhecida, ou o documento não refletiu o disco: apenas abre o arquivo.
  if (job.oldText === undefined) return;
  if (!(await waitForText(doc, job.newText, 2000))) return;

  const text = doc.getText();
  const edits = computeEdits(job.oldText, text);
  if (edits.length === 0) return;

  const deco = createDecorationTypes();
  const totalChars = edits.reduce((sum, e) => sum + (e.end - e.start), 0);
  const cps = Math.max(10, c.get('charsPerSecond', 600));
  const speedup = 1 + queue.length; // fila grande: anima mais rápido
  const duration = Math.min((totalChars / cps) * 1000, c.get('maxDurationPerFileMs', 5000)) / speedup;
  const followCursor = c.get('followCursor', true);

  let cancelled = false;
  let skipped = false;
  handle.cancel = () => { cancelled = true; };
  handle.skip = () => { skipped = true; };

  const subs = [
    vscode.workspace.onDidChangeTextDocument((ev) => {
      if (ev.document === doc && ev.contentChanges.length > 0) cancelled = true;
    }),
    vscode.window.onDidChangeVisibleTextEditors((eds) => {
      if (!eds.includes(editor)) cancelled = true;
    }),
  ];

  const pos = (offset) => doc.positionAt(offset);
  const range = (a, b) => new vscode.Range(pos(a), pos(b));

  const removedMarkers = edits
    .filter((e) => e.removedLines > 0 || (e.end === e.start && e.removedText.length > 0))
    .map((e) => {
      const p = pos(e.start);
      const label = e.removedLines > 0
        ? `− ${e.removedLines} linha${e.removedLines > 1 ? 's' : ''} removida${e.removedLines > 1 ? 's' : ''}`
        : '− trecho removido';
      return { range: new vscode.Range(p, p), renderOptions: { after: { contentText: label } } };
    });

  updateStatus(`$(loading~spin) ${shortName(job.uri)}`);
  editor.setDecorations(deco.removed, removedMarkers);

  const start = Date.now();
  let lastCursorLine = -1;
  try {
    while (!cancelled) {
      const progress = skipped || duration <= 0 ? 1 : Math.min(1, (Date.now() - start) / duration);
      let budget = Math.round(totalChars * progress);
      const hidden = [];
      const typed = [];
      let cursor = null;

      for (const e of edits) {
        const len = e.end - e.start;
        const shown = Math.min(len, budget);
        budget -= shown;
        if (shown > 0) typed.push(range(e.start, e.start + shown));
        if (shown < len) {
          hidden.push(range(e.start + shown, e.end));
          if (!cursor) cursor = pos(e.start + shown);
        }
      }

      editor.setDecorations(deco.hidden, hidden);
      editor.setDecorations(deco.typed, typed);
      editor.setDecorations(deco.lines, typed);
      editor.setDecorations(deco.cursor, cursor ? [new vscode.Range(cursor, cursor)] : []);

      if (followCursor && cursor && cursor.line !== lastCursorLine) {
        lastCursorLine = cursor.line;
        editor.revealRange(new vscode.Range(cursor, cursor), vscode.TextEditorRevealType.InCenterIfOutsideViewport);
      }

      if (progress >= 1) break;
      await sleep(TICK_MS);
    }
  } finally {
    subs.forEach((s) => s.dispose());
    deco.hidden.dispose();
    deco.cursor.dispose();
  }

  // Mantém o destaque por um tempo depois de terminar.
  const keep = cancelled ? 0 : c.get('highlightDurationMs', 3000);
  setTimeout(() => {
    deco.typed.dispose();
    deco.lines.dispose();
    deco.removed.dispose();
  }, keep);
}

// ---------------------------------------------------------------------------
// Sincronização com o DeepSeek Harness: registra as pastas abertas como Workspaces
// ---------------------------------------------------------------------------

let secrets;
let output;
let askedToConnect = false;
/** Endereço do DSH iniciado pelo Connect EveryWhere (porta pode ser aleatória). Tem prioridade sobre liveCoding.dsh.url. */
let sessionBaseUrl;

function dshClient() {
  const baseUrl = sessionBaseUrl || cfg().get('dsh.url', 'http://127.0.0.1:3080');
  const store = {
    get: (key) => secrets.get(`liveCoding.dsh.${key}`),
    set: (key, value) => secrets.store(`liveCoding.dsh.${key}`, value),
  };
  return new DshClient({ baseUrl, store });
}

function log(message) {
  if (output) output.appendLine(`[${new Date().toLocaleTimeString()}] ${message}`);
}

async function offerConnect(message) {
  if (askedToConnect) return;
  askedToConnect = true;
  const choice = await vscode.window.showWarningMessage(message, 'Conectar');
  if (choice === 'Conectar') await vscode.commands.executeCommand('liveCoding.dshConnect');
}

/**
 * Registra cada pasta aberta no VS Code como Workspace do DSH.
 * @param {boolean} interactive - comando manual: mostra o resultado e os erros.
 */
async function syncWorkspaces(interactive = false) {
  if (!interactive && !cfg().get('dsh.syncWorkspace', true)) return;
  const folders = (vscode.workspace.workspaceFolders || []).filter((f) => f.uri.scheme === 'file');
  if (folders.length === 0) {
    if (interactive) vscode.window.showInformationMessage('Live Coding: nenhuma pasta aberta para sincronizar.');
    return;
  }
  const client = dshClient();
  if (!(await client.hasToken())) {
    if (interactive) await vscode.commands.executeCommand('liveCoding.dshConnect');
    else offerConnect('Live Coding: conecte ao DeepSeek Harness para sincronizar as pastas abertas como workspaces.');
    return;
  }

  const registered = [];
  for (const folder of folders) {
    try {
      const { workspace, created } = await client.registerWorkspace(folder.uri.fsPath);
      log(`${created ? 'Registrado' : 'Já registrado'}: ${workspace.path || folder.uri.fsPath} (${workspace.workspaceId})`);
      registered.push(folder.name);
    } catch (err) {
      log(`Falha ao registrar ${folder.uri.fsPath}: ${err.message}`);
      if (err instanceof DshError && err.status === 401) {
        offerConnect('Live Coding: o token do DeepSeek Harness não vale mais (o DSH reiniciou?). Conecte de novo.');
        if (interactive) vscode.window.showErrorMessage(`Live Coding: ${err.message}`);
        return;
      }
      if (interactive) vscode.window.showErrorMessage(`Live Coding: ${err.message}`);
      else vscode.window.setStatusBarMessage(`$(warning) DeepSeek Harness: ${err.message}`, 5000);
      return; // DSH fora do ar: não insiste nas outras pastas
    }
  }
  if (registered.length) {
    vscode.window.setStatusBarMessage(`$(check) DeepSeek Harness: ${registered.join(', ')} sincronizado`, 4000);
  }
}

async function dshConnect() {
  const input = await vscode.window.showInputBox({
    title: 'Conectar ao DeepSeek Harness',
    prompt: 'Cole o link de abertura do DSH (http://127.0.0.1:3080/?token=...) ou só o token.',
    password: true,
    ignoreFocusOut: true,
    validateInput: (value) => (parseLaunchInput(value) ? undefined : 'Link ou token inválido'),
  });
  const parsed = parseLaunchInput(input);
  if (!parsed) return;
  if (parsed.baseUrl && parsed.baseUrl !== cfg().get('dsh.url')) {
    await cfg().update('dsh.url', parsed.baseUrl, vscode.ConfigurationTarget.Global);
  }
  if (parsed.baseUrl) sessionBaseUrl = parsed.baseUrl;
  try {
    await dshClient().login(parsed.token);
  } catch (err) {
    vscode.window.showErrorMessage(`Live Coding: ${err.message}`);
    return;
  }
  askedToConnect = false;
  log('Conectado ao DeepSeek Harness');
  await syncWorkspaces(true);
}

/**
 * Chamado pelo Connect EveryWhere quando o DSH dele fica pronto: usa o mesmo endereço e
 * token, sem pedir o link ao usuário. Sem token (DSH já aberto antes), usa a credencial salva.
 * @param {{ baseUrl: string, token?: string }} session
 */
async function useDshSession(session) {
  if (!session || !session.baseUrl || !secrets) return;
  sessionBaseUrl = session.baseUrl;
  if (session.token && session.token !== (await secrets.get('liveCoding.dsh.token'))) {
    try {
      await dshClient().login(session.token);
      askedToConnect = false;
      log(`Conectado ao DeepSeek Harness pelo Connect EveryWhere (${session.baseUrl})`);
    } catch (err) {
      log(`Conexão automática falhou em ${session.baseUrl}: ${err.message}`);
    }
  }
  await syncWorkspaces();
}

// ---------------------------------------------------------------------------
// Barra de status e ativação
// ---------------------------------------------------------------------------

function shortName(uri) {
  return uri.path.split('/').pop();
}

function updateStatus(text) {
  if (!statusItem) return;
  if (text) statusItem.text = text;
  else statusItem.text = enabled ? '$(sparkle) Live Coding' : '$(circle-slash) Live Coding';
  statusItem.tooltip = enabled
    ? 'Live Coding ativo: arquivos alterados fora do editor serão abertos e animados. Clique para desligar.'
    : 'Live Coding desligado. Clique para ligar.';
}

/**
 * @param {vscode.ExtensionContext} context
 * @param {{ embedded?: boolean }} [host] - embedded: roda dentro do Connect EveryWhere, que
 *   chama useDshSession() quando o DSH está pronto; a sincronização inicial espera por isso.
 */
function activate(context, host = {}) {
  enabled = cfg().get('enabled', true);
  secrets = context.secrets;
  output = vscode.window.createOutputChannel('Live Coding');

  statusItem = vscode.window.createStatusBarItem(vscode.StatusBarAlignment.Right, 100);
  statusItem.command = 'liveCoding.toggle';
  updateStatus();
  statusItem.show();

  const watcher = vscode.workspace.createFileSystemWatcher('**/*');

  context.subscriptions.push(
    output,
    statusItem,
    watcher,
    watcher.onDidChange((uri) => onFsEvent(uri, false)),
    watcher.onDidCreate((uri) => onFsEvent(uri, true)),
    watcher.onDidDelete((uri) => cache.delete(uri.toString())),

    vscode.workspace.onWillSaveTextDocument((ev) => {
      recentlySaved.set(ev.document.uri.toString(), Date.now());
    }),
    vscode.workspace.onDidSaveTextDocument((doc) => {
      const key = doc.uri.toString();
      recentlySaved.set(key, Date.now());
      cache.set(key, doc.getText());
    }),
    vscode.workspace.onDidChangeWorkspaceFolders(() => {
      rebuildCache();
      syncWorkspaces().catch((err) => log(`Erro na sincronização: ${err.message}`));
    }),
    vscode.workspace.onDidChangeConfiguration((ev) => {
      if (ev.affectsConfiguration('liveCoding.enabled')) {
        enabled = cfg().get('enabled', true);
        updateStatus();
      }
      if (ev.affectsConfiguration('liveCoding.dsh.syncWorkspace') && cfg().get('dsh.syncWorkspace', true)) {
        syncWorkspaces().catch((err) => log(`Erro na sincronização: ${err.message}`));
      }
    }),
    vscode.commands.registerCommand('liveCoding.dshConnect', () => dshConnect()),
    vscode.commands.registerCommand('liveCoding.dshSync', () => syncWorkspaces(true)),

    vscode.commands.registerCommand('liveCoding.toggle', async () => {
      await cfg().update('enabled', !enabled, vscode.ConfigurationTarget.Global);
      enabled = !enabled;
      if (!enabled) {
        queue.length = 0;
        if (running) running.cancel();
      }
      updateStatus();
    }),
    vscode.commands.registerCommand('liveCoding.skip', () => {
      if (running) running.skip();
    }),
    vscode.commands.registerCommand('liveCoding.rebuildCache', async () => {
      await rebuildCache();
      vscode.window.setStatusBarMessage(`Live Coding: ${cache.size} arquivos indexados`, 3000);
    }),
  );

  rebuildCache().catch((err) => console.error('[live-coding]', err));
  if (!host.embedded) syncWorkspaces().catch((err) => log(`Erro na sincronização: ${err.message}`));
}

function deactivate() {
  queue.length = 0;
  if (running) running.cancel();
}

module.exports = { activate, deactivate, useDshSession };
