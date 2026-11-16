package com.basicly;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The app's per-question grammar: grammar/lines.gbnf (the shared base, and what the shell always uses)
 * with its X-line rules narrowed to the tools search offered for THIS question. The X line can then only
 * name an offered tool, with exactly the argument keys of that tool's "# desc:" line, each a JSON string
 * (e.g. note_add needs "text"). When no tool is offered there is no X line at all. Pure Java.
 *
 * The base must have a one-line {@code call ::= ...} rule and a one-line {@code line ::= ...} rule; if it
 * does not (a hand-edited grammar), it is used unchanged.
 */
public final class ToolGrammar {
    private ToolGrammar() {}

    private static final Pattern CALL = Pattern.compile("(?m)^call[ \\t]+::=.*$");
    private static final Pattern LINE = Pattern.compile("(?m)^line[ \\t]+::=.*$");
    private static final Pattern ROOT = Pattern.compile("(?m)^root[ \\t]+::=.*$");
    private static final Pattern DESC = Pattern.compile("^[a-z][a-z0-9_]* (\\{[^}]*\\})");
    private static final Pattern KEY = Pattern.compile("\"([a-z_][a-z0-9_]*)\"\\s*:");

    /** The argument keys in a desc like {@code note_add {"text":"..."} - ...}, in order (none for {@code {}}). */
    public static List<String> argKeys(String desc) {
        List<String> keys = new ArrayList<>();
        Matcher m = DESC.matcher(desc == null ? "" : desc);
        if (!m.find()) return keys;
        Matcher k = KEY.matcher(m.group(1));
        while (k.find()) if (!keys.contains(k.group(1)) && !k.group(1).equals("tool")) keys.add(k.group(1));
        return keys;
    }

    /** {@code base} narrowed to {@code offered} (see the class comment). */
    public static String forTools(String base, List<Tools.Tool> offered) {
        Matcher call = CALL.matcher(base), line = LINE.matcher(base);
        if (!call.find() || !line.find()) return base;
        if (offered == null || offered.isEmpty()) {
            return line.replaceFirst(Matcher.quoteReplacement(
                    "line  ::= (\"S \" | \"T \" | \"G \") text   # (basicly: no tool offered for this question: no X line)"));
        }
        StringBuilder alts = new StringBuilder(), rules = new StringBuilder();
        for (Tools.Tool t : offered) {
            String r = "tool-" + t.name.replace('_', '-');
            alts.append(alts.length() == 0 ? "" : " | ").append(r);
            rules.append('\n').append(r).append(" ::= \"\\\"").append(t.name).append("\\\"\"");
            for (String k : argKeys(t.desc)) rules.append(" sp \",\" sp \"\\\"").append(k).append("\\\"\" sp \":\" sp string");
        }
        String narrowed = "call   ::= \"{\" sp \"\\\"tool\\\"\" sp \":\" sp (" + alts + ") sp \"}\"   # (basicly: the tools offered for this question)"
                + rules;
        return call.replaceFirst(Matcher.quoteReplacement(narrowed));
    }

    /** The fixed first line of a tool-first reply. A free S line there let the model run one sentence on to
     *  max tokens (it could not end the line, since the X line had to follow), so the line is given. */
    public static final String TOOL_FIRST_LINE = "S One moment.";

    /**
     * {@link #forTools}, and the reply must be {@link #TOOL_FIRST_LINE} then an X line calling one of {@code offered}
     * (then anything; the pipeline stops at the X line). Unchanged when nothing is offered or the base has no
     * one-line {@code root ::= ...} rule.
     */
    public static String requireCall(String base, List<Tools.Tool> offered) {
        String g = forTools(base, offered);
        Matcher root = ROOT.matcher(g);
        if (offered == null || offered.isEmpty() || g.equals(base) || !root.find()) return g;
        return root.replaceFirst(Matcher.quoteReplacement(
                "root  ::= \"" + TOOL_FIRST_LINE + "\\n\" \"X \" call (\"\\n\" line)* \"\\n\"?   # (basicly: search found only tools: call one first)"));
    }

    /**
     * The reply after a tool result (round 2 on): prompt rule 3, "Answer from it in one S line", as grammar: exactly
     * one S line, then the end. A second free S line let the 1.5B model add "S I do not know that." after a real
     * answer (disk_usage, M3 iteration 2). Barring only S moved that urge into whatever stayed allowed: made-up
     * "T https://..." lines with T allowed, runaway G "diagrams" with G allowed (evidence/iter2/g1-*, g3-*). M4 (the
     * G channel) has to revisit this if a diagram after a tool result is wanted. Unchanged from the no-X grammar
     * ({@link #forTools} with nothing offered) when the base has no one-line {@code root ::= ...} rule.
     */
    public static String afterTool(String base) {
        String g = forTools(base, List.of());
        Matcher root = ROOT.matcher(g);
        if (g.equals(base) || !root.find()) return g;
        return root.replaceFirst(Matcher.quoteReplacement(
                "root  ::= sline \"\\n\"?   # (basicly: after a tool result: one S line, then the end)"));
    }

    /** M4: the fixed first line of a diagram-first reply (a free S line before a forced block runs on, as tool
     *  first found; so the line is given and the model only chooses the diagram and what follows it). */
    public static final String DIAGRAM_FIRST_LINE = "S Here is a diagram.";

    /**
     * M4, diagram first: the reply is {@link #DIAGRAM_FIRST_LINE}, then a DOT digraph as G lines, one edge per line
     * (1 to 6 edges, each {@code a -> b} with an optional short label; a node is a short quoted name: unquoted, the
     * model wrote DOT keywords as names, "node -> edge", a syntax error), {@code G }}, then at most one T line (the sources). On the Pixel the 1.5B model filled every edge
     * allowed with repeats (12 of 12, then a junk S line), so the block is short and nothing but T follows it. Every reply this grammar allows is valid DOT
     * that passes Graphics.check and the stricter check, and stays far inside the Graphviz limits. The tool rules
     * are those of {@link #forTools} with nothing offered. Unchanged when the base has no one-line root/line rules.
     */
    public static String requireDiagram(String base) {
        String g = forTools(base, List.of());
        Matcher root = ROOT.matcher(g);
        if (g.equals(base) || !root.find()) return g;
        return root.replaceFirst(Matcher.quoteReplacement(
                "root  ::= \"" + DIAGRAM_FIRST_LINE + "\\n\" \"G digraph {\\n\" gedge (\"\\n\" gedge){0,5} \"\\nG }\" (\"\\nT \" text)? \"\\n\"?   # (basicly: a diagram was asked for)\n"
                + "gedge ::= \"G   \" gnode \" -> \" gnode (\" [label=\\\"\" glabel \"\\\"]\")?\n"
                + "gnode ::= \"\\\"\" glabel \"\\\"\"\n"
                + "glabel ::= [A-Za-z0-9] [A-Za-z0-9 ,.]{0,23}"));
    }

    /** The grammar text for a reply: null when the grammar is off, the base when tool narrowing is off. */
    public static String forOptions(String base, Model.Options o) {
        if (!o.grammar) return null;
        if (!o.toolGrammar) return base;
        if (o.afterTool) return afterTool(base);
        if (o.requireTool) return requireCall(base, o.firstTools.isEmpty() ? o.tools : o.firstTools);
        if (o.requireDiagram) return requireDiagram(base);
        return forTools(base, o.tools);
    }
}
