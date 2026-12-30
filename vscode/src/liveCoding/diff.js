'use strict';

// Limite de células da tabela LCS (~16 MB). Acima disso, o trecho central vira um único bloco.
const MAX_CELLS = 4_000_000;

/** Divide o texto em linhas, mantendo o terminador ("\n" ou "\r\n") em cada uma. */
function splitLines(text) {
  const lines = [];
  let start = 0;
  for (let i = 0; i < text.length; i++) {
    if (text.charCodeAt(i) === 10) {
      lines.push(text.slice(start, i + 1));
      start = i + 1;
    }
  }
  if (start < text.length) lines.push(text.slice(start));
  return lines;
}

function lineOffsets(lines) {
  const offsets = new Array(lines.length + 1);
  offsets[0] = 0;
  for (let i = 0; i < lines.length; i++) offsets[i + 1] = offsets[i] + lines[i].length;
  return offsets;
}

/**
 * Diff por linhas (LCS). Retorna blocos { oldStart, oldEnd, newStart, newEnd } em índices de linha
 * (fim exclusivo).
 */
function diffLines(a, b) {
  let pre = 0;
  while (pre < a.length && pre < b.length && a[pre] === b[pre]) pre++;
  let suf = 0;
  while (
    suf < a.length - pre &&
    suf < b.length - pre &&
    a[a.length - 1 - suf] === b[b.length - 1 - suf]
  ) suf++;

  const aMid = a.slice(pre, a.length - suf);
  const bMid = b.slice(pre, b.length - suf);
  if (aMid.length === 0 && bMid.length === 0) return [];
  if (aMid.length === 0 || bMid.length === 0 || (aMid.length + 1) * (bMid.length + 1) > MAX_CELLS) {
    return [{ oldStart: pre, oldEnd: a.length - suf, newStart: pre, newEnd: b.length - suf }];
  }

  const n = aMid.length;
  const m = bMid.length;
  const w = m + 1;
  const dp = new Uint32Array((n + 1) * w);
  for (let i = n - 1; i >= 0; i--) {
    for (let j = m - 1; j >= 0; j--) {
      dp[i * w + j] = aMid[i] === bMid[j]
        ? dp[(i + 1) * w + j + 1] + 1
        : Math.max(dp[(i + 1) * w + j], dp[i * w + j + 1]);
    }
  }

  const hunks = [];
  let i = 0;
  let j = 0;
  let cur = null;
  const open = () => { if (!cur) cur = { oldStart: pre + i, newStart: pre + j }; };
  const close = () => {
    if (cur) {
      cur.oldEnd = pre + i;
      cur.newEnd = pre + j;
      hunks.push(cur);
      cur = null;
    }
  };
  while (i < n || j < m) {
    if (i < n && j < m && aMid[i] === bMid[j]) {
      close();
      i++;
      j++;
    } else if (j < m && (i >= n || dp[i * w + j + 1] >= dp[(i + 1) * w + j])) {
      open();
      j++;
    } else {
      open();
      i++;
    }
  }
  close();
  return hunks;
}

function countNewlines(s) {
  let c = 0;
  for (let i = 0; i < s.length; i++) if (s.charCodeAt(i) === 10) c++;
  return c;
}

/**
 * Calcula os trechos do texto novo que devem ser "digitados".
 * Cada edição: { start, end } (offsets no texto novo), removedText e removedLines
 * (quantas linhas a mais existiam no texto antigo naquele trecho).
 */
function computeEdits(oldText, newText) {
  const a = splitLines(oldText);
  const b = splitLines(newText);
  const aOff = lineOffsets(a);
  const bOff = lineOffsets(b);

  return diffLines(a, b)
    .map((h) => {
      const oldChunk = oldText.slice(aOff[h.oldStart], aOff[h.oldEnd]);
      const start = bOff[h.newStart];
      const end = bOff[h.newEnd];
      const newChunk = newText.slice(start, end);

      // Refina para nível de caractere: só o miolo que realmente mudou é animado.
      const max = Math.min(oldChunk.length, newChunk.length);
      let p = 0;
      while (p < max && oldChunk[p] === newChunk[p]) p++;
      let s = 0;
      while (s < max - p && oldChunk[oldChunk.length - 1 - s] === newChunk[newChunk.length - 1 - s]) s++;

      const removedText = oldChunk.slice(p, oldChunk.length - s);
      const addedText = newChunk.slice(p, newChunk.length - s);
      return {
        start: start + p,
        end: end - s,
        removedText,
        removedLines: Math.max(0, countNewlines(removedText) - countNewlines(addedText)),
      };
    })
    .filter((e) => e.end > e.start || e.removedText.length > 0);
}

module.exports = { computeEdits, diffLines, splitLines };
