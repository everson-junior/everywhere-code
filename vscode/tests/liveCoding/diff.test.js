'use strict';

const assert = require('node:assert');
const test = require('node:test');
const { computeEdits } = require('../../src/liveCoding/diff');

/** Reconstrói o texto antigo a partir do novo, desfazendo as edições. */
function undo(newText, edits) {
  let out = newText;
  for (const e of [...edits].reverse()) out = out.slice(0, e.start) + e.removedText + out.slice(e.end);
  return out;
}

test('textos iguais não geram edições', () => {
  assert.deepStrictEqual(computeEdits('a\nb\n', 'a\nb\n'), []);
});

test('arquivo novo anima tudo', () => {
  const edits = computeEdits('', 'linha 1\nlinha 2\n');
  assert.deepStrictEqual(edits.map((e) => [e.start, e.end]), [[0, 16]]);
});

test('mudança dentro de uma linha anima só o trecho alterado', () => {
  const edits = computeEdits('const x = 1;\n', 'const x = 42;\n');
  assert.strictEqual(edits.length, 1);
  assert.strictEqual('const x = 42;\n'.slice(edits[0].start, edits[0].end), '42');
});

test('vários blocos e remoções', () => {
  const oldText = 'a\nb\nc\nd\ne\nf\n';
  const newText = 'a\nB\nc\ne\nf\ng\n';
  const edits = computeEdits(oldText, newText);
  assert.strictEqual(undo(newText, edits), oldText);
  assert.ok(edits.some((e) => e.removedLines === 1));
});

test('CRLF', () => {
  const oldText = 'a\r\nb\r\nc\r\n';
  const newText = 'a\r\nx\r\ny\r\nc\r\n';
  assert.strictEqual(undo(newText, computeEdits(oldText, newText)), oldText);
});

test('aleatório: edições sempre reconstroem o texto antigo', () => {
  const pick = () => ['foo', 'bar', 'baz', '', '  x', 'qux'][Math.floor(Math.random() * 6)];
  for (let k = 0; k < 300; k++) {
    const gen = () => Array.from({ length: Math.floor(Math.random() * 12) }, pick).join('\n');
    const oldText = gen();
    const newText = gen();
    assert.strictEqual(undo(newText, computeEdits(oldText, newText)), oldText);
  }
});
