'use strict';
// Gera casos aleatórios e o resultado de vscode/src/liveCoding/diff.js para comparar com o porte Java
// (DiffCrossCheck). Uso: node crosscheck-diff.js <arquivo-saida> [casos]
const fs = require('node:fs');
const path = require('node:path');
const { computeEdits } = require(path.join(__dirname, '..', '..', 'vscode', 'src', 'liveCoding', 'diff.js'));

const out = process.argv[2];
const count = Number(process.argv[3] || 2000);
const pool = ['foo', 'bar', 'baz', '', '  x', 'qux', 'á é', 'x\r', '{', '}', 'foo bar', '\t'];
const b64 = (s) => Buffer.from(s, 'utf16le').toString('base64');
const gen = () => Array.from({ length: Math.floor(Math.random() * 20) }, () => pool[Math.floor(Math.random() * pool.length)]).join(Math.random() < 0.2 ? '\r\n' : '\n');
const lines = [];
for (let k = 0; k < count; k++) {
  const a = gen();
  const b = Math.random() < 0.1 ? a : gen();
  const edits = computeEdits(a, b).map((e) => `${e.start},${e.end},${e.removedLines},${b64(e.removedText)}`).join(';');
  lines.push(`${b64(a)}|${b64(b)}|${edits}`);
}
fs.writeFileSync(out, lines.join('\n'));