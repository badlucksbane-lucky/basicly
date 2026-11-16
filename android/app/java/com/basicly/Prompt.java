package com.basicly;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** bin/ask's prompt assembly, byte for byte (including $(...)'s trailing-newline stripping). Pure Java. */
public final class Prompt {
    private Prompt() {}

    /** The system message: prompts/prefix.txt as $(cat ...) gives it. */
    public static String system(String prefixFileText) {
        return Text.stripTrailingNewlines(prefixFileText);
    }

    /**
     * The user message. {@code passageTexts} are the passage files' contents, in the order of
     * {@code passageIds}; {@code toolDescs} the offered tools' desc lines.
     */
    public static String user(String question, List<String> passageIds, List<String> passageTexts, List<String> toolDescs) {
        StringBuilder ctx = new StringBuilder();
        for (int i = 0; i < passageIds.size(); i++) {
            ctx.append("[passage ").append(passageIds.get(i)).append("]\n")
               .append(Text.stripTrailingNewlines(passageTexts.get(i))).append("\n\n");
        }
        if (ctx.length() == 0) ctx.append("(none)\n");
        StringBuilder tools = new StringBuilder();
        for (String d : toolDescs) tools.append(toolLine(Text.stripTrailingNewlines(d))).append('\n');
        if (tools.length() == 0) tools.append("(none)\n");
        return "Passages:\n" + ctx + "\nTools:\n" + tools + "\nQuestion: " + question;
    }

    private static final Pattern NO_ARGS = Pattern.compile("^([a-z][a-z0-9_]*) \\{\\}(.*)$", Pattern.DOTALL);
    private static final Pattern ARGS = Pattern.compile("^([a-z][a-z0-9_]*) \\{(.*)$", Pattern.DOTALL);

    /**
     * A tool's "# desc:" line as the prompt shows it: the exact X line that calls it, then the description.
     * {@code now {} - the time} -> {@code X {"tool":"now"} - the time};
     * {@code note_add {"text":"..."} - save} -> {@code X {"tool":"note_add","text":"..."} - save}.
     * Any other shape is shown unchanged. bin/ask does the same with sed.
     */
    public static String toolLine(String desc) {
        Matcher m = NO_ARGS.matcher(desc);
        if (m.matches()) return "X {\"tool\":\"" + m.group(1) + "\"}" + m.group(2);
        m = ARGS.matcher(desc);
        if (m.matches()) return "X {\"tool\":\"" + m.group(1) + "\"," + m.group(2);
        return desc;
    }

    /** Reads each passage file ("" when it vanished, as `cat` of a missing file gives nothing on stdout). */
    public static List<String> readPassages(File lib, List<String> ids) {
        List<String> out = new ArrayList<>();
        for (String id : ids) {
            String t;
            try { t = Text.read(new File(lib, id + ".txt")); } catch (IOException e) { t = ""; }
            out.add(t);
        }
        return out;
    }
}
