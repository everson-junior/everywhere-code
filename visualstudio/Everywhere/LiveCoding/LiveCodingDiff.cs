using System;
using System.Collections.Generic;

// Porta de vscode/src/liveCoding/diff.js. Sem dependências do Visual Studio: o projeto
// Everywhere.Tests compila este arquivo diretamente.
namespace Everywhere.LiveCoding
{
    /// <summary>Bloco do diff por linhas, em índices de linha (fim exclusivo).</summary>
    internal readonly struct LineHunk
    {
        public LineHunk(int oldStart, int oldEnd, int newStart, int newEnd)
        {
            OldStart = oldStart;
            OldEnd = oldEnd;
            NewStart = newStart;
            NewEnd = newEnd;
        }

        public int OldStart { get; }
        public int OldEnd { get; }
        public int NewStart { get; }
        public int NewEnd { get; }
    }

    /// <summary>
    /// Trecho do texto novo que deve ser "digitado": [Start, End) em offsets do texto novo,
    /// o texto antigo que ele substitui e quantas linhas a mais existiam no texto antigo.
    /// </summary>
    internal sealed class LiveCodingEdit
    {
        public LiveCodingEdit(int start, int end, string removedText, int removedLines)
        {
            Start = start;
            End = end;
            RemovedText = removedText;
            RemovedLines = removedLines;
        }

        public int Start { get; }
        public int End { get; }
        public string RemovedText { get; }
        public int RemovedLines { get; }
    }

    internal static class LiveCodingDiff
    {
        /// <summary>Limite de células da tabela LCS (~16 MB). Acima disso, o trecho central vira um único bloco.</summary>
        public const long MaxCells = 4_000_000;

        /// <summary>Divide o texto em linhas, mantendo o terminador ("\n" ou "\r\n") em cada uma.</summary>
        public static List<string> SplitLines(string text)
        {
            var lines = new List<string>();
            var start = 0;
            for (var i = 0; i < text.Length; i++)
            {
                if (text[i] == '\n')
                {
                    lines.Add(text.Substring(start, i + 1 - start));
                    start = i + 1;
                }
            }
            if (start < text.Length) lines.Add(text.Substring(start));
            return lines;
        }

        private static int[] LineOffsets(List<string> lines)
        {
            var offsets = new int[lines.Count + 1];
            for (var i = 0; i < lines.Count; i++) offsets[i + 1] = offsets[i] + lines[i].Length;
            return offsets;
        }

        /// <summary>Diff por linhas (LCS) com corte de prefixo e sufixo comuns.</summary>
        public static List<LineHunk> DiffLines(IReadOnlyList<string> a, IReadOnlyList<string> b)
        {
            var pre = 0;
            while (pre < a.Count && pre < b.Count && string.Equals(a[pre], b[pre], StringComparison.Ordinal)) pre++;
            var suf = 0;
            while (suf < a.Count - pre && suf < b.Count - pre
                && string.Equals(a[a.Count - 1 - suf], b[b.Count - 1 - suf], StringComparison.Ordinal)) suf++;

            var n = a.Count - suf - pre;
            var m = b.Count - suf - pre;
            var hunks = new List<LineHunk>();
            if (n == 0 && m == 0) return hunks;
            if (n == 0 || m == 0 || (long)(n + 1) * (m + 1) > MaxCells)
            {
                hunks.Add(new LineHunk(pre, a.Count - suf, pre, b.Count - suf));
                return hunks;
            }

            var w = m + 1;
            var dp = new uint[(n + 1) * w];
            for (var i = n - 1; i >= 0; i--)
            {
                for (var j = m - 1; j >= 0; j--)
                {
                    dp[i * w + j] = string.Equals(a[pre + i], b[pre + j], StringComparison.Ordinal)
                        ? dp[(i + 1) * w + j + 1] + 1
                        : Math.Max(dp[(i + 1) * w + j], dp[i * w + j + 1]);
                }
            }

            int x = 0, y = 0;
            int curOld = -1, curNew = -1;
            void Open()
            {
                if (curOld < 0)
                {
                    curOld = pre + x;
                    curNew = pre + y;
                }
            }
            void Close()
            {
                if (curOld >= 0)
                {
                    hunks.Add(new LineHunk(curOld, pre + x, curNew, pre + y));
                    curOld = -1;
                    curNew = -1;
                }
            }

            while (x < n || y < m)
            {
                if (x < n && y < m && string.Equals(a[pre + x], b[pre + y], StringComparison.Ordinal))
                {
                    Close();
                    x++;
                    y++;
                }
                else if (y < m && (x >= n || dp[x * w + y + 1] >= dp[(x + 1) * w + y]))
                {
                    Open();
                    y++;
                }
                else
                {
                    Open();
                    x++;
                }
            }
            Close();
            return hunks;
        }

        private static int CountNewlines(string s)
        {
            var c = 0;
            foreach (var ch in s) if (ch == '\n') c++;
            return c;
        }

        /// <summary>Calcula os trechos do texto novo que devem ser "digitados".</summary>
        public static List<LiveCodingEdit> ComputeEdits(string oldText, string newText)
        {
            var a = SplitLines(oldText);
            var b = SplitLines(newText);
            var aOff = LineOffsets(a);
            var bOff = LineOffsets(b);

            var edits = new List<LiveCodingEdit>();
            foreach (var h in DiffLines(a, b))
            {
                var oldChunk = oldText.Substring(aOff[h.OldStart], aOff[h.OldEnd] - aOff[h.OldStart]);
                var start = bOff[h.NewStart];
                var end = bOff[h.NewEnd];
                var newChunk = newText.Substring(start, end - start);

                // Refina para nível de caractere: só o miolo que realmente mudou é animado.
                var max = Math.Min(oldChunk.Length, newChunk.Length);
                var p = 0;
                while (p < max && oldChunk[p] == newChunk[p]) p++;
                var s = 0;
                while (s < max - p && oldChunk[oldChunk.Length - 1 - s] == newChunk[newChunk.Length - 1 - s]) s++;

                var removedText = oldChunk.Substring(p, oldChunk.Length - s - p);
                var addedText = newChunk.Substring(p, newChunk.Length - s - p);
                var edit = new LiveCodingEdit(
                    start + p,
                    end - s,
                    removedText,
                    Math.Max(0, CountNewlines(removedText) - CountNewlines(addedText)));
                if (edit.End > edit.Start || edit.RemovedText.Length > 0) edits.Add(edit);
            }
            return edits;
        }
    }
}
