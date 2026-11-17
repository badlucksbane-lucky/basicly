package com.basicly;

import java.io.File;
import java.io.IOException;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * The tool registry and {@code bin/tool}'s call rules. Each entry carries the same desc/words/mode as
 * the shell tool's header lines (tested against basicly/tools/*). Outputs are what the shell tool
 * prints, trailing newline included; the pipeline turns newlines into spaces, as bin/ask does.
 */
public final class Tools {
    public static final int MAX_OUTPUT = 2000;           // bin/tool: head -c 2000
    static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");

    /** The answer of a confirmation hook for a tool that changes something. */
    public enum Decision {
        ALLOW,          // run it (BASICLY_YES, or the user said yes)
        DENY,           // the user was asked and said no -> "refused by user"
        CANNOT_ASK      // nobody to ask -> "refused: <name> changes something and needs confirmation"
    }

    /** Asked before every tool whose mode is not "read". M3's confirm dialog implements this. */
    public interface Confirm {
        Decision confirm(String name, String json);
    }

    /** M2's default: nobody can be asked, so changing tools are refused. */
    public static final Confirm REFUSE = (name, json) -> Decision.CANNOT_ASK;
    /** The headless "yes" extra (= BASICLY_YES=1). */
    public static final Confirm ALLOW = (name, json) -> Decision.ALLOW;

    public abstract static class Tool {
        public final String name, desc, words, mode;
        protected Tool(String name, String desc, String words, String mode) {
            this.name = name; this.desc = desc; this.words = words; this.mode = mode;
        }
        /** Run with the parsed call object; return what the shell tool would print (with its newline). */
        public abstract String run(Map<String, Object> call) throws Exception;
        /**
         * Checked before the confirmation is asked: a refusal (what the tool prints, with its newline) or null to
         * go on. note_add's guardian check is here, so an over-limit note is denied without ever being shown in
         * the confirm dialog, whatever the answer would have been (and checked again by run itself).
         */
        public String precheck(Map<String, Object> call) { return null; }
    }

    private final Map<String, Tool> byName = new TreeMap<>();
    private final Guard guard;

    /** An empty registry whose pipeline is guarded by {@code guard} (never null: see {@link Guard}). */
    public Tools(Guard guard) {
        if (guard == null) throw new IllegalArgumentException("no guardian");
        this.guard = guard;
    }

    /** The guardian of this registry's note_add and of the {@link Basicly} pipeline that runs it. */
    public Guard guard() { return guard; }

    public Tools add(Tool t) { byName.put(t.name, t); return this; }

    /** Every tool, sorted by name (the order of the shell's tools/* glob). */
    public List<Tool> all() { return new ArrayList<>(byName.values()); }

    public Tool get(String name) { return byName.get(name); }

    static final String BATTERY_DESC = "battery {} - battery level and charging state of the phone";
    static final String BATTERY_WORDS = "battery charge charging charged power level percent left plugged";
    static final String DISK_DESC = "disk_usage {\"path\":\"~\"} - used and free space for a folder";
    static final String DISK_WORDS = "disk storage space full free used capacity left phone";

    /**
     * The registry the app uses: battery, disk_usage, note_add, now. {@code device} (the phone: BatteryManager,
     * StatFs) backs battery and disk_usage; null = they answer {@code error: not available yet} (plain-JVM tests,
     * parity). {@code guard}: the guardian (the APK's list in the app, {@link DataInstaller#guard}); never null.
     */
    public static Tools standard(File libraryDir, Clock clock, Device device, Guard guard) {
        Tools t = new Tools(guard);
        if (device == null) {
            t.add(new NotYet("battery", BATTERY_DESC, BATTERY_WORDS, "read"))
             .add(new NotYet("disk_usage", DISK_DESC, DISK_WORDS, "read"));
        } else {
            t.add(new Battery(device)).add(new DiskUsage(device));
        }
        return t.add(new NoteAdd(libraryDir, clock, guard)).add(new Now(clock));
    }

    // ---- the device behind battery and disk_usage (Android: DeviceInfo) ----

    /** What the battery tool reports. */
    public static final class BatteryState {
        public final int percentage;          // 0..100, or -1 when unknown
        public final String status;           // CHARGING DISCHARGING FULL NOT_CHARGING UNKNOWN
        public final double temperature;      // Celsius
        public final String plugged;          // AC USB WIRELESS NONE
        public BatteryState(int percentage, String status, double temperature, String plugged) {
            this.percentage = percentage; this.status = status; this.temperature = temperature; this.plugged = plugged;
        }
    }

    /** One filesystem's numbers in bytes (StatFs: total, free, available to the app). */
    public static final class DiskStat {
        public final long total, free, avail;
        public DiskStat(long total, long free, long avail) { this.total = total; this.free = free; this.avail = avail; }
        public long used() { return Math.max(0, total - free); }
    }

    /** The phone. Implemented by DeviceInfo (android.*); tests use a fake. */
    public interface Device {
        BatteryState battery() throws Exception;
        /** StatFs of an already-allowed, absolute path. */
        DiskStat stat(String path) throws Exception;
        /** Shared storage, what "~" means: /storage/emulated/0. */
        String sharedStorage();
        /** The other folders disk_usage may report on (the app's own dirs); never null. */
        List<String> appDirs();
    }

    /** battery {}: {"percentage":N,"status":"...","temperature":T,"plugged":"..."} (T: Celsius, one decimal). */
    static final class Battery extends Tool {
        private final Device device;
        Battery(Device d) { super("battery", BATTERY_DESC, BATTERY_WORDS, "read"); device = d; }
        @Override public String run(Map<String, Object> call) throws Exception { return batteryJson(device.battery()) + "\n"; }
    }

    static String batteryJson(BatteryState b) {
        return "{\"percentage\":" + b.percentage + ",\"status\":\"" + b.status + "\",\"temperature\":"
                + String.format(Locale.ROOT, "%.1f", b.temperature) + ",\"plugged\":\"" + b.plugged + "\"}";
    }

    /** BatteryManager.BATTERY_STATUS_* (stable API values) as the battery tool's status names. */
    public static String batteryStatus(int code) {
        switch (code) {
            case 2: return "CHARGING";
            case 3: return "DISCHARGING";
            case 4: return "NOT_CHARGING";
            case 5: return "FULL";
            default: return "UNKNOWN";          // 1 = BATTERY_STATUS_UNKNOWN, and anything else
        }
    }

    /** BatteryManager.BATTERY_PLUGGED_* bits (AC 1, USB 2, WIRELESS 4, DOCK 8) as the plugged name; 0 = NONE. */
    public static String batteryPlugged(int bits) {
        if ((bits & 1) != 0) return "AC";
        if ((bits & 2) != 0) return "USB";
        if ((bits & 4) != 0) return "WIRELESS";
        if ((bits & 8) != 0) return "AC";       // a dock is mains power (BATTERY_PLUGGED_DOCK, API 33+)
        return "NONE";
    }

    /** The sticky ACTION_BATTERY_CHANGED intent's level/scale as a percentage (-1 when unknown). */
    public static int batteryPercent(int level, int scale) {
        if (level < 0 || scale <= 0) return -1;
        return (int) Math.round(level * 100.0 / scale);
    }

    /**
     * disk_usage {"path":...}: one df -h-like line for the folder's filesystem,
     * {@code <path>: size 110G, used 53G, avail 57G, use 49%}. size = StatFs total, used = total - free,
     * avail = available to apps, use% = ceil(used * 100 / (used + avail)) (as df). Sizes in 1024 units like
     * toybox df -h: one decimal below 10, else rounded to a whole number.
     */
    static final class DiskUsage extends Tool {
        private final Device device;
        DiskUsage(Device d) { super("disk_usage", DISK_DESC, DISK_WORDS, "read"); device = d; }
        @Override public String run(Map<String, Object> call) throws Exception {
            String path = allowedPath(call.get("path"), device.sharedStorage(), device.appDirs());
            if (path == null) {
                return "error: path not allowed: " + Json.raw(call.get("path")) + " (allowed: ~ = " + device.sharedStorage()
                        + (device.appDirs().isEmpty() ? "" : ", " + String.join(", ", device.appDirs())) + ")\n";
            }
            return diskLine(path, device.stat(path)) + "\n";
        }
    }

    static String diskLine(String path, DiskStat d) {
        long used = d.used(), avail = Math.max(0, d.avail);
        long pct = used + avail <= 0 ? 0 : (used * 100 + (used + avail) - 1) / (used + avail);
        return path + ": size " + human(d.total) + ", used " + human(used) + ", avail " + human(avail) + ", use " + pct + "%";
    }

    /** toybox df -h's sizes: bytes in 1024 units (K M G T P), one decimal below 10, else rounded. */
    static String human(long bytes) {
        if (bytes < 1024) return Long.toString(Math.max(0, bytes));
        String units = "KMGTPE";
        double v = bytes;
        int u = -1;
        while (u < units.length() - 1 && (v >= 1024 || u < 0)) { v /= 1024; u++; }
        // rounding may carry into the next unit (1023.6K -> 1.0M)
        if (v >= 10 && Math.round(v) >= 1024 && u < units.length() - 1) { v /= 1024; u++; }
        if (v < 10) {
            double r = Math.round(v * 10) / 10.0;
            if (r >= 10) return "10" + units.charAt(u);
            return String.format(Locale.ROOT, "%.1f", r) + units.charAt(u);
        }
        return Math.round(v) + "" + units.charAt(u);
    }

    /**
     * The folder disk_usage may report on, or null when it is not allowed. Absent, empty or "~" = shared storage;
     * "~/x" = shared storage + "/x"; "/sdcard" (and below) = shared storage (and below). Otherwise the path must be
     * shared storage or one of {@code appDirs}, or below one. No "." or ".." segments; never touches the disk.
     */
    static String allowedPath(Object raw, String shared, List<String> appDirs) {
        String p = raw == null ? "" : raw instanceof String ? (String) raw : null;
        if (p == null) return null;                                  // a number, a boolean: not a path
        p = p.trim();
        if (p.isEmpty() || p.equals("~")) return shared;
        if (p.startsWith("~/")) p = shared + p.substring(1);
        else if (p.equals("/sdcard") || p.startsWith("/sdcard/")) p = shared + p.substring("/sdcard".length());
        if (!p.startsWith("/")) return null;
        while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        for (String seg : p.split("/")) if (seg.equals(".") || seg.equals("..")) return null;
        if (p.contains("//")) return null;
        List<String> roots = new ArrayList<>();
        roots.add(shared);
        if (appDirs != null) roots.addAll(appDirs);
        for (String r : roots) if (r != null && !r.isEmpty() && (p.equals(r) || p.startsWith(r + "/"))) return p;
        return null;
    }

    /**
     * bin/tool: validate and run one call, given as the JSON text after "X ". Never throws; the result
     * is the text bin/tool prints.
     */
    @SuppressWarnings("unchecked")
    public String call(String json, Confirm confirm) {
        // jq -r 'if type == "object" then (.tool // "") else "" end' over every value in the input,
        // then $(...) strips the trailing newlines
        List<Object> values = Json.parseSequence(json == null ? "" : json, null);
        StringBuilder printed = new StringBuilder();
        for (Object v : values) {
            printed.append(v instanceof Map ? Json.raw(((Map<String, Object>) v).get("tool")) : "").append('\n');
        }
        String name = Text.stripTrailingNewlines(printed.toString());
        if (!NAME.matcher(name).matches()) return "error: bad tool call\n";
        Tool t = byName.get(name);
        if (t == null) return "error: no such tool: " + name + "\n";
        Map<String, Object> call = values.get(0) instanceof Map ? (Map<String, Object>) values.get(0) : new TreeMap<>();
        String refused = t.precheck(call);
        if (refused != null) return refused;
        if (!"read".equals(t.mode)) {
            Decision d = confirm == null ? Decision.CANNOT_ASK : confirm.confirm(name, json);
            if (d == Decision.DENY) return "refused by user\n";
            if (d != Decision.ALLOW) return "refused: " + name + " changes something and needs confirmation\n";
        }
        String out;
        try {
            out = t.run(call);
        } catch (Exception e) {
            out = "error: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()) + "\n";
        }
        if (out == null) out = "";
        return out.length() > MAX_OUTPUT ? out.substring(0, MAX_OUTPUT) : out;
    }

    // ---- the tools ----

    /** Registered so search finds it; used for battery/disk_usage when there is no device (plain-JVM tests). */
    static final class NotYet extends Tool {
        NotYet(String name, String desc, String words, String mode) { super(name, desc, words, mode); }
        @Override public String run(Map<String, Object> call) { return "error: not available yet\n"; }
    }

    /** tools/now: `date`, i.e. "%a %b %e %H:%M:%S %Z %Y" ("Sat Nov 14 09:30:00 CST 2026"). */
    static final class Now extends Tool {
        static final DateTimeFormatter DATE =
                DateTimeFormatter.ofPattern("EEE MMM ppd HH:mm:ss zzz yyyy", Locale.US);
        private final Clock clock;
        Now(Clock clock) {
            super("now", "now {} - the current date and time", "time date today clock day week month year hour now", "read");
            this.clock = clock;
        }
        @Override public String run(Map<String, Object> call) { return format(ZonedDateTime.now(clock)) + "\n"; }
        static String format(ZonedDateTime t) { return DATE.format(t); }
    }

    /**
     * tools/note_add: saves {"text": ...} as library/note-YYYYmmdd-HHMMSS.txt, source user. The guardian scores the
     * text first: over the limit (or a failed guardian) -> denied, nothing written, whatever the confirmation said.
     */
    static final class NoteAdd extends Tool {
        static final DateTimeFormatter ID = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US);
        static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US);
        private final File lib;
        private final Clock clock;
        private final Guard guard;
        NoteAdd(File lib, Clock clock, Guard guard) {
            super("note_add", "note_add {\"text\":\"...\"} - save a fact the user stated as a new library passage",
                    "remember save note store keep", "write");
            if (guard == null) throw new IllegalArgumentException("no guardian");
            this.lib = lib;
            this.clock = clock;
            this.guard = guard;
        }
        /** tools/note_add's text: jq -r '.text // ""' in $(...) (trailing newlines stripped). */
        private static String text(Map<String, Object> call) { return Text.stripTrailingNewlines(Json.raw(call.get("text"))); }
        /** The guardian's denial of this text, or null when it is at or under the limit. */
        String denial(String text) {
            Guard.Score g = guard.score(text);
            if (!g.over) return null;
            return g.error ? "denied: guardian score=error (the guardian failed), nothing saved\n"
                    : "denied: guardian score=" + g.score + " limit=" + g.limit + " (over the limit), nothing saved\n";
        }
        @Override public String precheck(Map<String, Object> call) {
            String text = text(call);
            return text.isEmpty() ? null : denial(text);    // an empty text: run's own "error: no text given"
        }
        @Override public String run(Map<String, Object> call) throws IOException {
            String text = text(call);
            if (text.isEmpty()) return "error: no text given\n";
            String denied = denial(text);
            if (denied != null) return denied;
            ZonedDateTime t = ZonedDateTime.now(clock);
            String id = "note-" + ID.format(t);
            Text.writeAtomic(new File(lib, id + ".txt"), "source: user\ndate: " + DAY.format(t) + "\n\n" + text + "\n");
            return "saved as " + id + "\n";
        }
    }
}
