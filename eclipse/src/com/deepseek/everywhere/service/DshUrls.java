package com.deepseek.everywhere.service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Utilitários sem dependências do Eclipse para passar a pasta da IDE à página do DSH
 * (UNIFIED.md, contrato 2).
 */
public final class DshUrls {

    public static final String FOLDER_PARAM = "dsh-ide-folder";

    private DshUrls() {}

    /** Retorna a URL com {@code dsh-ide-folder=<pasta codificada>}, substituindo um valor existente. */
    public static String withFolder(String url, String folder) {
        if (url == null || url.isEmpty()) return url;
        String fragment = "";
        int hash = url.indexOf('#');
        if (hash >= 0) {
            fragment = url.substring(hash);
            url = url.substring(0, hash);
        }
        String base = url;
        String query = "";
        int q = url.indexOf('?');
        if (q >= 0) {
            base = url.substring(0, q);
            query = url.substring(q + 1);
        }

        StringBuilder kept = new StringBuilder();
        if (!query.isEmpty()) {
            for (String part : query.split("&", -1)) {
                if (part.isEmpty()) continue;
                int eq = part.indexOf('=');
                String name = eq >= 0 ? part.substring(0, eq) : part;
                if (FOLDER_PARAM.equals(name)) continue;
                if (kept.length() > 0) kept.append('&');
                kept.append(part);
            }
        }
        if (folder != null && !folder.isEmpty()) {
            if (kept.length() > 0) kept.append('&');
            kept.append(FOLDER_PARAM).append('=').append(encode(folder));
        }
        return kept.length() > 0 ? base + "?" + kept + fragment : base + fragment;
    }

    /** Codificação de componente de URL (espaço vira %20, não '+'). */
    public static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** Literal de string JSON/JavaScript seguro para interpolar em código executado no navegador. */
    public static String jsonString(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 2).append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\u2028' -> sb.append("\\u2028");
                case '\u2029' -> sb.append("\\u2029");
                case '<' -> sb.append("\\u003c");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.append('"').toString();
    }

    /** Script que entrega a pasta nova à página sem recarregar. */
    public static String setFolderScript(String folder) {
        return "window.__dshIdeSetFolder && window.__dshIdeSetFolder(" + jsonString(folder) + ")";
    }
}
