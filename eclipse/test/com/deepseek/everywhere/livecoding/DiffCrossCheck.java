package com.deepseek.everywhere.livecoding;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** Compara LineDiff com a saída de diff.js gerada por crosscheck-diff.js (mesmos casos). */
public final class DiffCrossCheck {
    public static void main(String[] args) throws Exception {
        List<String> lines = Files.readAllLines(Path.of(args[0]), StandardCharsets.UTF_8);
        int mismatches = 0;
        for (String line : lines) {
            String[] parts = line.split("\\|", -1);
            String a = dec(parts[0]);
            String b = dec(parts[1]);
            List<String> actual = new ArrayList<>();
            for (LineDiff.Edit e : LineDiff.computeEdits(a, b)) {
                actual.add(e.start() + "," + e.end() + "," + e.removedLines() + ","
                        + Base64.getEncoder().encodeToString(e.removedText().getBytes(StandardCharsets.UTF_16LE)));
            }
            String got = String.join(";", actual);
            if (!got.equals(parts[2])) {
                if (mismatches++ < 5) System.out.println("DIFERENTE: js=" + parts[2] + " java=" + got);
            }
        }
        System.out.println(lines.size() + " casos comparados com diff.js, " + mismatches + " diferenças");
        if (mismatches > 0) System.exit(1);
    }

    private static String dec(String s) {
        return new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_16LE);
    }
}