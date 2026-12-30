package com.deepseek.everywhere.livecoding;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import com.deepseek.everywhere.service.DshUrls;

/**
 * Testes em Java puro (sem JUnit/OSGi) dos mesmos casos de vscode/tests/liveCoding/diff.test.js,
 * mais o auxiliar de URL do contrato 2. Rodar com eclipse/test/run-tests.ps1.
 */
public final class LineDiffTest {

    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        test("textos iguais não geram edições", () ->
                check(LineDiff.computeEdits("a\nb\n", "a\nb\n").isEmpty(), "esperava lista vazia"));

        test("arquivo novo anima tudo", () -> {
            List<LineDiff.Edit> edits = LineDiff.computeEdits("", "linha 1\nlinha 2\n");
            check(edits.size() == 1 && edits.get(0).start() == 0 && edits.get(0).end() == 16,
                    "esperava [[0,16]], veio " + edits);
        });

        test("mudança dentro de uma linha anima só o trecho alterado", () -> {
            List<LineDiff.Edit> edits = LineDiff.computeEdits("const x = 1;\n", "const x = 42;\n");
            check(edits.size() == 1, "esperava 1 edição");
            String shown = "const x = 42;\n".substring(edits.get(0).start(), edits.get(0).end());
            check(shown.equals("42"), "esperava '42', veio '" + shown + "'");
        });

        test("vários blocos e remoções", () -> {
            String oldText = "a\nb\nc\nd\ne\nf\n";
            String newText = "a\nB\nc\ne\nf\ng\n";
            List<LineDiff.Edit> edits = LineDiff.computeEdits(oldText, newText);
            check(undo(newText, edits).equals(oldText), "undo não reconstruiu o texto antigo");
            check(edits.stream().anyMatch(e -> e.removedLines() == 1), "esperava uma edição com removedLines == 1");
        });

        test("CRLF", () -> {
            String oldText = "a\r\nb\r\nc\r\n";
            String newText = "a\r\nx\r\ny\r\nc\r\n";
            check(undo(newText, LineDiff.computeEdits(oldText, newText)).equals(oldText), "undo CRLF");
        });

        test("aleatório: edições sempre reconstroem o texto antigo", () -> {
            long seed = System.nanoTime();
            Random random = new Random(seed);
            String[] pool = {"foo", "bar", "baz", "", "  x", "qux"};
            for (int k = 0; k < 300; k++) {
                String oldText = gen(random, pool);
                String newText = gen(random, pool);
                check(undo(newText, LineDiff.computeEdits(oldText, newText)).equals(oldText),
                        "seed " + seed + ": falhou para " + quote(oldText) + " -> " + quote(newText));
            }
        });

        test("acima de MAX_CELLS vira um único bloco", () -> {
            StringBuilder a = new StringBuilder();
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 2100; i++) {
                a.append("a").append(i).append('\n');
                b.append("b").append(i).append('\n');
            }
            List<LineDiff.Hunk> hunks = LineDiff.diffLines(LineDiff.splitLines(a.toString()), LineDiff.splitLines(b.toString()));
            check(hunks.size() == 1 && hunks.get(0).equals(new LineDiff.Hunk(0, 2100, 0, 2100)), "veio " + hunks);
        });

        test("dsh-ide-folder: adiciona, substitui e codifica", () -> {
            String folder = "C:\\Users\\Fulano\\Meu Projeto&1";
            String enc = "C%3A%5CUsers%5CFulano%5CMeu%20Projeto%261";
            eq(DshUrls.withFolder("http://127.0.0.1:3080/", folder), "http://127.0.0.1:3080/?dsh-ide-folder=" + enc);
            eq(DshUrls.withFolder("http://127.0.0.1:3080/?token=abc", folder),
                    "http://127.0.0.1:3080/?token=abc&dsh-ide-folder=" + enc);
            eq(DshUrls.withFolder("http://h/?dsh-ide-folder=old&token=abc#x", "/tmp/a"),
                    "http://h/?token=abc&dsh-ide-folder=%2Ftmp%2Fa#x");
            eq(DshUrls.withFolder("http://h/?a=1&dsh-ide-folder=x&dsh-ide-folder=y", "z"), "http://h/?a=1&dsh-ide-folder=z");
            eq(DshUrls.withFolder("http://h/?dsh-ide-folder=x", ""), "http://h/");
        });

        test("script __dshIdeSetFolder com string JSON", () -> {
            eq(DshUrls.setFolderScript("C:\\a \"b\"\n</script>"),
                    "window.__dshIdeSetFolder && window.__dshIdeSetFolder(\"C:\\\\a \\\"b\\\"\\n\\u003c/script>\")");
        });

        System.out.println(passed + " passaram, " + failed + " falharam");
        if (failed > 0) System.exit(1);
    }

    /** Reconstrói o texto antigo a partir do novo, desfazendo as edições. */
    private static String undo(String newText, List<LineDiff.Edit> edits) {
        String out = newText;
        List<LineDiff.Edit> reversed = new ArrayList<>(edits);
        java.util.Collections.reverse(reversed);
        for (LineDiff.Edit e : reversed) out = out.substring(0, e.start()) + e.removedText() + out.substring(e.end());
        return out;
    }

    private static String gen(Random random, String[] pool) {
        int n = random.nextInt(12);
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < n; i++) parts.add(pool[random.nextInt(pool.length)]);
        return String.join("\n", parts);
    }

    private static String quote(String s) {
        return "\"" + s.replace("\n", "\\n") + "\"";
    }

    private static void eq(String actual, String expected) {
        check(actual.equals(expected), "esperava\n  " + expected + "\nveio\n  " + actual);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void test(String name, Runnable body) {
        try {
            body.run();
            passed++;
            System.out.println("ok   " + name);
        } catch (Throwable t) {
            failed++;
            System.out.println("FAIL " + name + ": " + t.getMessage());
        }
    }
}
