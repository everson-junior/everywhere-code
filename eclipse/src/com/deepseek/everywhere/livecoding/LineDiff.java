package com.deepseek.everywhere.livecoding;

import java.util.ArrayList;
import java.util.List;

/**
 * Porte fiel de vscode/src/liveCoding/diff.js (sem dependências do Eclipse).
 * Offsets são índices UTF-16 (char), como em JavaScript.
 */
public final class LineDiff {

    /** Limite de células da tabela LCS (~16 MB). Acima disso, o trecho central vira um único bloco. */
    public static final long MAX_CELLS = 4_000_000L;

    private LineDiff() {}

    /** Bloco do diff por linhas, em índices de linha (fim exclusivo). */
    public record Hunk(int oldStart, int oldEnd, int newStart, int newEnd) {}

    /**
     * Trecho do texto novo que deve ser "digitado": [start, end) no texto novo, o texto removido
     * e quantas linhas a mais existiam no texto antigo naquele trecho.
     */
    public record Edit(int start, int end, String removedText, int removedLines) {}

    /** Divide o texto em linhas, mantendo o terminador ("\n" ou "\r\n") em cada uma. */
    public static List<String> splitLines(String text) {
        List<String> lines = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                lines.add(text.substring(start, i + 1));
                start = i + 1;
            }
        }
        if (start < text.length()) lines.add(text.substring(start));
        return lines;
    }

    private static int[] lineOffsets(List<String> lines) {
        int[] offsets = new int[lines.size() + 1];
        offsets[0] = 0;
        for (int i = 0; i < lines.size(); i++) offsets[i + 1] = offsets[i] + lines.get(i).length();
        return offsets;
    }

    /** Diff por linhas (LCS) com corte de prefixo/sufixo comuns. */
    public static List<Hunk> diffLines(List<String> a, List<String> b) {
        int pre = 0;
        while (pre < a.size() && pre < b.size() && a.get(pre).equals(b.get(pre))) pre++;
        int suf = 0;
        while (suf < a.size() - pre
                && suf < b.size() - pre
                && a.get(a.size() - 1 - suf).equals(b.get(b.size() - 1 - suf))) suf++;

        List<String> aMid = a.subList(pre, a.size() - suf);
        List<String> bMid = b.subList(pre, b.size() - suf);
        List<Hunk> hunks = new ArrayList<>();
        if (aMid.isEmpty() && bMid.isEmpty()) return hunks;
        if (aMid.isEmpty() || bMid.isEmpty()
                || (long) (aMid.size() + 1) * (long) (bMid.size() + 1) > MAX_CELLS) {
            hunks.add(new Hunk(pre, a.size() - suf, pre, b.size() - suf));
            return hunks;
        }

        int n = aMid.size();
        int m = bMid.size();
        int w = m + 1;
        int[] dp = new int[(n + 1) * w];
        for (int i = n - 1; i >= 0; i--) {
            String ai = aMid.get(i);
            for (int j = m - 1; j >= 0; j--) {
                dp[i * w + j] = ai.equals(bMid.get(j))
                        ? dp[(i + 1) * w + j + 1] + 1
                        : Math.max(dp[(i + 1) * w + j], dp[i * w + j + 1]);
            }
        }

        int i = 0;
        int j = 0;
        int curOldStart = -1;
        int curNewStart = -1;
        while (i < n || j < m) {
            if (i < n && j < m && aMid.get(i).equals(bMid.get(j))) {
                if (curOldStart >= 0) { // close()
                    hunks.add(new Hunk(curOldStart, pre + i, curNewStart, pre + j));
                    curOldStart = -1;
                }
                i++;
                j++;
            } else if (j < m && (i >= n || dp[i * w + j + 1] >= dp[(i + 1) * w + j])) {
                if (curOldStart < 0) { // open()
                    curOldStart = pre + i;
                    curNewStart = pre + j;
                }
                j++;
            } else {
                if (curOldStart < 0) {
                    curOldStart = pre + i;
                    curNewStart = pre + j;
                }
                i++;
            }
        }
        if (curOldStart >= 0) hunks.add(new Hunk(curOldStart, pre + i, curNewStart, pre + j));
        return hunks;
    }

    private static int countNewlines(String s) {
        int c = 0;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) == '\n') c++;
        return c;
    }

    /** Calcula os trechos do texto novo que devem ser "digitados". */
    public static List<Edit> computeEdits(String oldText, String newText) {
        List<String> a = splitLines(oldText);
        List<String> b = splitLines(newText);
        int[] aOff = lineOffsets(a);
        int[] bOff = lineOffsets(b);

        List<Edit> edits = new ArrayList<>();
        for (Hunk h : diffLines(a, b)) {
            String oldChunk = oldText.substring(aOff[h.oldStart()], aOff[h.oldEnd()]);
            int start = bOff[h.newStart()];
            int end = bOff[h.newEnd()];
            String newChunk = newText.substring(start, end);

            // Refina para nível de caractere: só o miolo que realmente mudou é animado.
            int max = Math.min(oldChunk.length(), newChunk.length());
            int p = 0;
            while (p < max && oldChunk.charAt(p) == newChunk.charAt(p)) p++;
            int s = 0;
            while (s < max - p
                    && oldChunk.charAt(oldChunk.length() - 1 - s) == newChunk.charAt(newChunk.length() - 1 - s)) s++;

            String removedText = oldChunk.substring(p, oldChunk.length() - s);
            String addedText = newChunk.substring(p, newChunk.length() - s);
            Edit e = new Edit(start + p, end - s, removedText,
                    Math.max(0, countNewlines(removedText) - countNewlines(addedText)));
            if (e.end() > e.start() || !e.removedText().isEmpty()) edits.add(e);
        }
        return edits;
    }
}
