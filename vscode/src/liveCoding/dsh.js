'use strict';

// Cliente mínimo da API HTTP do DeepSeek Harness (sem dependência do vscode, para ser testável).
//
// Protocolo (DSH 2.0.6):
//   GET  /connect?token=<launch token>&interactions=none  -> 302 + Set-Cookie (credencial de API)
//   POST /api/<endpoint>  { type: 'client-request', rpcId, method: <endpoint>, payload: { args } }
//        -> { type: 'server-response', rpcId, result: { ok, value } | { ok: false, error } }

const http = require('http');
const https = require('https');
const crypto = require('crypto');

const TIMEOUT_MS = 10000;

class DshError extends Error {
  constructor(message, { status, code } = {}) {
    super(message);
    this.name = 'DshError';
    this.status = status;
    this.code = code;
  }
}

/**
 * Aceita o link de abertura do DSH (http://127.0.0.1:3080/?token=...) ou só o token.
 * @returns {{ token: string, baseUrl?: string } | undefined}
 */
function parseLaunchInput(input) {
  const text = String(input || '').trim();
  if (!text) return undefined;
  if (/^https?:\/\//i.test(text)) {
    let url;
    try {
      url = new URL(text);
    } catch {
      return undefined;
    }
    const token = url.searchParams.get('token');
    if (!token) return undefined;
    return { token, baseUrl: url.origin };
  }
  return /^[A-Za-z0-9_-]+$/.test(text) ? { token: text } : undefined;
}

/** Normaliza o caminho para o registro do DSH: letra de unidade maiúscula no Windows. */
function normalizeFolderPath(fsPath) {
  return /^[a-z]:/.test(fsPath) ? fsPath[0].toUpperCase() + fsPath.slice(1) : fsPath;
}

function request(baseUrl, path, { method = 'GET', headers = {}, body } = {}) {
  return new Promise((resolve, reject) => {
    let url;
    try {
      url = new URL(path, baseUrl);
    } catch (err) {
      reject(new DshError(`URL inválida do DeepSeek Harness: ${baseUrl}`));
      return;
    }
    const lib = url.protocol === 'https:' ? https : http;
    const req = lib.request(url, { method, headers, timeout: TIMEOUT_MS }, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => resolve({
        status: res.statusCode,
        headers: res.headers,
        text: Buffer.concat(chunks).toString('utf8'),
      }));
    });
    req.on('timeout', () => req.destroy(new DshError('Tempo esgotado ao falar com o DeepSeek Harness')));
    req.on('error', (err) => reject(err instanceof DshError
      ? err
      : new DshError(`DeepSeek Harness indisponível em ${baseUrl}: ${err.message}`, { code: err.code })));
    if (body !== undefined) req.write(body);
    req.end();
  });
}

/** Troca o token de abertura por um cookie de API ("nome=valor"). */
async function connect(baseUrl, token) {
  const query = new URLSearchParams({ token, interactions: 'none' });
  const res = await request(baseUrl, `/connect?${query}`);
  if (res.status === 401) throw new DshError('Token do DeepSeek Harness inválido ou expirado', { status: 401 });
  if (res.status !== 302) throw new DshError(`Resposta inesperada de /connect: HTTP ${res.status}`, { status: res.status });
  const setCookie = [].concat(res.headers['set-cookie'] || [])[0];
  const pair = setCookie && setCookie.split(';', 1)[0].trim();
  if (!pair || !pair.includes('=')) throw new DshError('O DeepSeek Harness não devolveu a credencial de API');
  return pair;
}

/** Chama um endpoint Remote. Retorna o valor ou lança DshError (status 401 = credencial inválida). */
async function call(baseUrl, cookie, endpoint, args) {
  const rpcId = crypto.randomUUID();
  const body = JSON.stringify({ type: 'client-request', rpcId, method: endpoint, payload: { args } });
  const res = await request(baseUrl, `/api/${endpoint}`, {
    method: 'POST',
    headers: {
      'content-type': 'application/json',
      'content-length': Buffer.byteLength(body),
      cookie,
    },
    body,
  });
  if (res.status === 401 || res.status === 403) {
    throw new DshError('Credencial do DeepSeek Harness recusada', { status: res.status });
  }
  if (res.status !== 200) throw new DshError(`HTTP ${res.status} em ${endpoint}: ${res.text.slice(0, 200)}`, { status: res.status });
  let message;
  try {
    message = JSON.parse(res.text);
  } catch {
    throw new DshError(`Resposta não-JSON em ${endpoint}`);
  }
  const result = message && message.result;
  if (!result) throw new DshError(`Resposta inválida em ${endpoint}`);
  if (!result.ok) {
    const error = result.error || {};
    throw new DshError(error.message || `Falha em ${endpoint}`, { code: error.code });
  }
  return result.value;
}

/**
 * Sessão com o DSH: guarda o cookie e reconecta com o token quando ele é recusado.
 * `store` tem get/set assíncronos para 'token' e 'cookie' (no VS Code, SecretStorage).
 */
class DshClient {
  constructor({ baseUrl, store }) {
    this.baseUrl = baseUrl;
    this.store = store;
  }

  async hasToken() {
    return Boolean(await this.store.get('token'));
  }

  async login(token) {
    const cookie = await connect(this.baseUrl, token);
    await this.store.set('token', token);
    await this.store.set('cookie', cookie);
  }

  async call(endpoint, args) {
    let cookie = await this.store.get('cookie');
    if (cookie) {
      try {
        return await call(this.baseUrl, cookie, endpoint, args);
      } catch (err) {
        if (!(err instanceof DshError) || (err.status !== 401 && err.status !== 403)) throw err;
      }
    }
    const token = await this.store.get('token');
    if (!token) throw new DshError('DeepSeek Harness não conectado', { status: 401 });
    cookie = await connect(this.baseUrl, token); // 401 aqui: o DSH reiniciou e o token mudou
    await this.store.set('cookie', cookie);
    return call(this.baseUrl, cookie, endpoint, args);
  }

  /** Registra (ou resolve) a pasta como Workspace. Retorna { workspace, created }. */
  registerWorkspace(fsPath) {
    return this.call('workspace/create', { request: { path: normalizeFolderPath(fsPath) } });
  }
}

module.exports = { DshClient, DshError, connect, call, parseLaunchInput, normalizeFolderPath };
