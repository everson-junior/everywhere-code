'use strict';

const assert = require('node:assert');
const http = require('node:http');
const test = require('node:test');
const { DshClient, DshError, parseLaunchInput, normalizeFolderPath } = require('../../src/liveCoding/dsh');

/** Servidor falso que imita /connect e /api/workspace/create do DSH. */
function fakeDsh() {
  const state = { token: 'tok-1', cookies: new Set(), workspaces: new Map(), connects: 0 };
  const server = http.createServer((req, res) => {
    const url = new URL(req.url, 'http://x');
    if (req.method === 'GET' && url.pathname === '/connect') {
      if (url.searchParams.get('token') !== state.token || url.searchParams.get('interactions') !== 'none') {
        res.writeHead(401).end('unauthorized');
        return;
      }
      state.connects++;
      const cookie = `dsh-session-${state.connects}`;
      state.cookies.add(cookie);
      res.writeHead(302, { location: './api/remote.mux', 'set-cookie': `dsh=${cookie}; Path=/; HttpOnly` }).end();
      return;
    }
    if (req.method === 'POST' && url.pathname === '/api/workspace/create') {
      const cookie = (req.headers.cookie || '').replace(/^dsh=/, '');
      if (!state.cookies.has(cookie)) {
        res.writeHead(401).end('unauthorized');
        return;
      }
      let raw = '';
      req.on('data', (c) => { raw += c; });
      req.on('end', () => {
        const msg = JSON.parse(raw);
        assert.strictEqual(req.headers['content-type'], 'application/json');
        assert.strictEqual(msg.type, 'client-request');
        assert.strictEqual(msg.method, 'workspace/create');
        const { path } = msg.payload.args.request;
        let result;
        if (path === 'C:\\nao-existe') {
          result = { ok: false, error: { code: 'workspace/invalid-path', message: 'cannot create', details: {} } };
        } else {
          const created = !state.workspaces.has(path);
          if (created) state.workspaces.set(path, `ws-${state.workspaces.size + 1}`);
          result = { ok: true, value: { workspace: { workspaceId: state.workspaces.get(path), path }, created } };
        }
        res.writeHead(200, { 'content-type': 'application/json' });
        res.end(JSON.stringify({ type: 'server-response', rpcId: msg.rpcId, result }));
      });
      return;
    }
    res.writeHead(404).end();
  });
  return new Promise((resolve) => server.listen(0, '127.0.0.1', () => {
    resolve({ server, state, baseUrl: `http://127.0.0.1:${server.address().port}` });
  }));
}

function memoryStore() {
  const map = new Map();
  return { map, get: async (k) => map.get(k), set: async (k, v) => { map.set(k, v); } };
}

test('parseLaunchInput aceita link de abertura ou token', () => {
  assert.deepStrictEqual(parseLaunchInput('http://127.0.0.1:3080/?token=abc_-1'), { token: 'abc_-1', baseUrl: 'http://127.0.0.1:3080' });
  assert.deepStrictEqual(parseLaunchInput('  abc-123 '), { token: 'abc-123' });
  assert.strictEqual(parseLaunchInput('http://127.0.0.1:3080/'), undefined);
  assert.strictEqual(parseLaunchInput('tem espaço'), undefined);
  assert.strictEqual(parseLaunchInput(''), undefined);
});

test('normalizeFolderPath deixa a unidade em maiúscula', () => {
  assert.strictEqual(normalizeFolderPath('c:\\Users\\x'), 'C:\\Users\\x');
  assert.strictEqual(normalizeFolderPath('/home/x'), '/home/x');
});

test('registra a pasta e é idempotente', async (t) => {
  const { server, state, baseUrl } = await fakeDsh();
  t.after(() => server.close());
  const client = new DshClient({ baseUrl, store: memoryStore() });
  await client.login('tok-1');
  const first = await client.registerWorkspace('c:\\proj');
  assert.deepStrictEqual(first, { workspace: { workspaceId: 'ws-1', path: 'C:\\proj' }, created: true });
  const second = await client.registerWorkspace('C:\\proj');
  assert.strictEqual(second.created, false);
  assert.strictEqual(state.connects, 1);
});

test('reconecta com o token quando o cookie é recusado', async (t) => {
  const { server, state, baseUrl } = await fakeDsh();
  t.after(() => server.close());
  const store = memoryStore();
  const client = new DshClient({ baseUrl, store });
  await client.login('tok-1');
  state.cookies.clear(); // o DSH perdeu o Peer da API
  const { created } = await client.registerWorkspace('C:\\proj');
  assert.strictEqual(created, true);
  assert.strictEqual(state.connects, 2);
  assert.strictEqual(store.map.get('cookie'), 'dsh=dsh-session-2');
});

test('token inválido (DSH reiniciado) vira DshError 401', async (t) => {
  const { server, state, baseUrl } = await fakeDsh();
  t.after(() => server.close());
  const client = new DshClient({ baseUrl, store: memoryStore() });
  await client.login('tok-1');
  state.cookies.clear();
  state.token = 'tok-2';
  await assert.rejects(client.registerWorkspace('C:\\proj'), (err) => err instanceof DshError && err.status === 401);
  await assert.rejects(client.login('errado'), (err) => err instanceof DshError && err.status === 401);
});

test('erro do Host é repassado com o código', async (t) => {
  const { server, baseUrl } = await fakeDsh();
  t.after(() => server.close());
  const client = new DshClient({ baseUrl, store: memoryStore() });
  await client.login('tok-1');
  await assert.rejects(client.registerWorkspace('C:\\nao-existe'), (err) => err.code === 'workspace/invalid-path');
});

test('sem token não chama a rede', async () => {
  const client = new DshClient({ baseUrl: 'http://127.0.0.1:1', store: memoryStore() });
  assert.strictEqual(await client.hasToken(), false);
  await assert.rejects(client.registerWorkspace('C:\\proj'), (err) => err.status === 401);
});

test('DSH fora do ar vira DshError sem status', async () => {
  const store = memoryStore();
  await store.set('token', 't');
  const client = new DshClient({ baseUrl: 'http://127.0.0.1:1', store });
  await assert.rejects(client.registerWorkspace('C:\\proj'), (err) => err instanceof DshError && err.status === undefined);
});
