package com.deepseek.everywhere.ui

import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Contrato 2 (UNIFIED.md): informa à página do DSH a pasta aberta na IDE. */
object DshIdeFolder {
    const val PARAM = "dsh-ide-folder"

    /** Adiciona (ou substitui) `dsh-ide-folder=<pasta codificada>` na query da URL, preservando o fragmento. */
    fun withFolder(url: String, folder: String?): String {
        if (folder.isNullOrBlank()) return url
        val hashIdx = url.indexOf('#')
        val base = if (hashIdx >= 0) url.substring(0, hashIdx) else url
        val fragment = if (hashIdx >= 0) url.substring(hashIdx) else ""
        val qIdx = base.indexOf('?')
        val path = if (qIdx >= 0) base.substring(0, qIdx) else base
        val query = if (qIdx >= 0) base.substring(qIdx + 1) else ""
        val params = query.split('&')
            .filter { it.isNotEmpty() && it.substringBefore('=') != PARAM }
            .toMutableList()
        params.add(PARAM + "=" + URLEncoder.encode(folder, StandardCharsets.UTF_8).replace("+", "%20"))
        return path + "?" + params.joinToString("&") + fragment
    }

    /** Script para avisar a página já carregada (`window.__dshIdeSetFolder`). */
    fun setFolderScript(folder: String): String =
        "window.__dshIdeSetFolder && window.__dshIdeSetFolder(${jsonString(folder)});"

    fun jsonString(s: String): String {
        val sb = StringBuilder(s.length + 2).append('"')
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\u2028' -> sb.append("\\u2028")
                '\u2029' -> sb.append("\\u2029")
                else -> if (c < ' ') sb.append(String.format("\\u%04x", c.code)) else sb.append(c)
            }
        }
        return sb.append('"').toString()
    }
}
