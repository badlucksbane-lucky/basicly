package com.basicly;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

/**
 * The Java side of tests/run.sh's shell-parity checks (run on the step node next to basicly's bin/):
 *   search  <libdir> <questions-file> <top> <min|->   same output shape as the bin/search loop in run.sh
 *   prompt  <basicly-root> <libdir> <question> <out-prefix>   writes <out-prefix>.system / .user (raw)
 *   ask-mock <basicly-root> <libdir> <logdir> <outdir> <question>...   bin/ask with tests/mock-model
 *   stats   <logdir>                                   bin/stats
 *   now                                                tools/now
 */
public final class ParityCli {
    public static void main(String[] a) throws Exception {
        PrintStream out = new PrintStream(System.out, true, "UTF-8");
        Clock clock = Clock.systemDefaultZone();
        switch (a[0]) {
            case "search": {
                File lib = new File(a[1]);
                int top = Integer.parseInt(a[3]);
                Integer min = a[4].equals("-") ? null : Integer.valueOf(a[4]);
                Tools tools = Tools.standard(lib, clock);
                for (String q : lines(a[2])) {
                    out.print("== " + q + "\n");
                    for (Search.Hit h : Search.library(lib, q, min, top)) out.print(h + "\n");
                    out.print("-- tools\n");
                    for (Search.Hit h : Search.tools(tools.all(), q, 1, top)) out.print(h + "\n");
                    out.print("-- first\n");
                    for (Search.Hit h : Search.first(Search.tools(tools.all(), q, 1, top), Search.library(lib, q, min, top))) out.print(h + "\n");
                }
                break;
            }
            case "prompt": {
                File root = new File(a[1]), lib = new File(a[2]);
                String q = a[3];
                Tools tools = Tools.standard(lib, clock);
                Basicly.Settings s = new Basicly.Settings();
                List<String> ids = Search.ids(Search.library(lib, q, s.minScore, s.top));
                List<String> descs = new ArrayList<>();
                for (String t : Search.ids(Search.tools(tools.all(), q, s.minToolScore, s.top))) descs.add(tools.get(t).desc);
                Text.writeAtomic(new File(a[4] + ".system"), Prompt.system(Text.read(new File(root, DataInstaller.PREFIX))));
                Text.writeAtomic(new File(a[4] + ".user"), Prompt.user(q, ids, Prompt.readPassages(lib, ids), descs));
                break;
            }
            case "ask-mock": {
                File root = new File(a[1]), lib = new File(a[2]), logDir = new File(a[3]), outDir = new File(a[4]);
                Basicly b = new Basicly(lib, logDir, Tools.standard(lib, clock), Text.read(new File(root, DataInstaller.PREFIX)),
                        new MockModel(), s -> {}, new Graphics.DotFileSink(outDir, clock), null, clock);
                for (int i = 5; i < a.length; i++) {
                    Basicly.Result r = b.ask(a[i], new Basicly.Settings(), null);
                    for (Basicly.Line l : r.lines) out.print(l + "\n");
                }
                break;
            }
            case "stats":
                out.print(LogStats.summarise(new File(a[1])));
                break;
            case "now":
                out.print(Tools.standard(new File("."), clock).call("{\"tool\":\"now\"}", null));
                break;
            default:
                throw new IllegalArgumentException(a[0]);
        }
        out.flush();
    }

    private static List<String> lines(String path) throws Exception {
        List<String> l = new ArrayList<>();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(path), StandardCharsets.UTF_8))) {
            String s;
            while ((s = r.readLine()) != null) l.add(s);
        }
        return l;
    }
}
