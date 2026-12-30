package com.deepseek.everywhere.livecoding

/**
 * Porte exato de vscode/src/liveCoding/diff.js.
 * Offsets são índices UTF-16 (como no JavaScript), iguais aos offsets de Document do IntelliJ.
 */
object LiveCodingDiff {
    /** Limite de células da tabela LCS (~16 MB). Acima disso, o trecho central vira um único bloco. */
    const val MAX_CELLS = 4_000_000L

    /** Bloco de diff em índices de linha (fim exclusivo). */
    data class Hunk(val oldStart: Int, val oldEnd: Int, val newStart: Int, val newEnd: Int)

    /**
     * Trecho do texto novo que deve ser "digitado": [start, end) no texto novo, o texto removido
     * e quantas linhas a mais existiam no texto antigo naquele trecho.
     */
    data class Edit(val start: Int, val end: Int, val removedText: String, val removedLines: Int)

    /** Divide o texto em linhas, mantendo o terminador ("\n" ou "\r\n") em cada uma. */
    fun splitLines(text: String): List<String> {
        val lines = ArrayList<String>()
        var start = 0
        for (i in text.indices) {
            if (text[i] == '\n') {
                lines.add(text.substring(start, i + 1))
                start = i + 1
            }
        }
        if (start < text.length) lines.add(text.substring(start))
        return lines
    }

    private fun lineOffsets(lines: List<String>): IntArray {
        val offsets = IntArray(lines.size + 1)
        for (i in lines.indices) offsets[i + 1] = offsets[i] + lines[i].length
        return offsets
    }

    /** Diff por linhas (LCS). */
    fun diffLines(a: List<String>, b: List<String>): List<Hunk> {
        var pre = 0
        while (pre < a.size && pre < b.size && a[pre] == b[pre]) pre++
        var suf = 0
        while (suf < a.size - pre && suf < b.size - pre && a[a.size - 1 - suf] == b[b.size - 1 - suf]) suf++

        val n = a.size - suf - pre
        val m = b.size - suf - pre
        if (n == 0 && m == 0) return emptyList()
        if (n == 0 || m == 0 || (n + 1).toLong() * (m + 1).toLong() > MAX_CELLS) {
            return listOf(Hunk(pre, a.size - suf, pre, b.size - suf))
        }

        // Ids inteiros para as linhas: mesma semântica de igualdade de strings, comparação mais barata.
        val ids = HashMap<String, Int>()
        val aMid = IntArray(n) { ids.getOrPut(a[pre + it]) { ids.size } }
        val bMid = IntArray(m) { ids.getOrPut(b[pre + it]) { ids.size } }

        val w = m + 1
        val dp = IntArray((n + 1) * w)
        for (i in n - 1 downTo 0) {
            for (j in m - 1 downTo 0) {
                dp[i * w + j] = if (aMid[i] == bMid[j]) {
                    dp[(i + 1) * w + j + 1] + 1
                } else {
                    maxOf(dp[(i + 1) * w + j], dp[i * w + j + 1])
                }
            }
        }

        val hunks = ArrayList<Hunk>()
        var i = 0
        var j = 0
        var curOld = -1
        var curNew = -1
        fun open() {
            if (curOld < 0) {
                curOld = pre + i
                curNew = pre + j
            }
        }
        fun close() {
            if (curOld >= 0) {
                hunks.add(Hunk(curOld, pre + i, curNew, pre + j))
                curOld = -1
                curNew = -1
            }
        }
        while (i < n || j < m) {
            if (i < n && j < m && aMid[i] == bMid[j]) {
                close()
                i++
                j++
            } else if (j < m && (i >= n || dp[i * w + j + 1] >= dp[(i + 1) * w + j])) {
                open()
                j++
            } else {
                open()
                i++
            }
        }
        close()
        return hunks
    }

    private fun countNewlines(s: String): Int = s.count { it == '\n' }

    /** Calcula os trechos do texto novo que devem ser "digitados". */
    fun computeEdits(oldText: String, newText: String): List<Edit> {
        val a = splitLines(oldText)
        val b = splitLines(newText)
        val aOff = lineOffsets(a)
        val bOff = lineOffsets(b)

        return diffLines(a, b)
            .map { h ->
                val oldChunk = oldText.substring(aOff[h.oldStart], aOff[h.oldEnd])
                val start = bOff[h.newStart]
                val end = bOff[h.newEnd]
                val newChunk = newText.substring(start, end)

                // Refina para nível de caractere: só o miolo que realmente mudou é animado.
                val max = minOf(oldChunk.length, newChunk.length)
                var p = 0
                while (p < max && oldChunk[p] == newChunk[p]) p++
                var s = 0
                while (s < max - p && oldChunk[oldChunk.length - 1 - s] == newChunk[newChunk.length - 1 - s]) s++

                val removedText = oldChunk.substring(p, oldChunk.length - s)
                val addedText = newChunk.substring(p, newChunk.length - s)
                Edit(
                    start = start + p,
                    end = end - s,
                    removedText = removedText,
                    removedLines = maxOf(0, countNewlines(removedText) - countNewlines(addedText)),
                )
            }
            .filter { it.end > it.start || it.removedText.isNotEmpty() }
    }
}
