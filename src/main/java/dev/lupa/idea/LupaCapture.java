package dev.lupa.idea;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One thing a watch captured, ready to show: a line's values, an error with the methods it passed
 * through, or one run through a block with its lines in the order they ran.
 */
final class LupaCapture {

    /** A place and the values there, as "name=value  name=value". */
    static final class Frame {
        final String where;
        final String values;
        final int line;

        Frame(String where, String values) {
            this.where = where;
            this.values = values;
            int colon = where.lastIndexOf(':');
            int parsed = 0;
            try {
                parsed = colon < 0 ? 0 : Integer.parseInt(where.substring(colon + 1).trim());
            } catch (NumberFormatException notALine) {
                parsed = 0;
            }
            this.line = parsed;
        }
    }

    final String watchId;
    /** The watched class, as the running application names it. */
    String className = "";
    final String title;
    final String agent;
    String time;
    /** The error, for an error watch; null otherwise. */
    final String error;
    final boolean block;
    final List<Frame> frames = new ArrayList<>();

    LupaCapture(String watchId, String title, String agent, String time, String error, boolean block) {
        this.watchId = watchId;
        this.title = title;
        this.agent = agent;
        this.time = time;
        this.error = error;
        this.block = block;
    }

    String key() {
        return watchId + "|" + agent + "|" + frames.get(0).where + "|" + frames.size() + "|" + (frames.isEmpty() ? "" : frames.get(0).values.hashCode()) + "|" + firstTime;
    }

    String firstTime = "";

    /**
     * Name and value pairs of one frame. Local variables come first; the object the method belongs
     * to ("this") is long and rarely the point, so it goes last.
     */
    static List<String[]> pairs(String values) {
        List<String[]> rows = new ArrayList<>();
        String[] own = null;
        for (String part : values.split("\\s{2,}(?=[\\w$.()\\[\\]]+=)")) {
            if (part.isBlank()) {
                continue;
            }
            int cut = part.indexOf('=');
            String[] pair = cut > 0 ? new String[] {part.substring(0, cut).trim(), part.substring(cut + 1)} : new String[] {"", part};
            if ("this".equals(pair[0])) {
                own = pair;
            } else {
                rows.add(pair);
            }
        }
        if (own != null) {
            rows.add(own);
        }
        return rows;
    }

    /** A value that a line set: its name, the new value, and what it was before (null when it is new). */
    static final class Change {
        final String name;
        final String value;
        final String was;
        final int line;

        Change(String name, String value, String was, int line) {
            this.name = name;
            this.value = value;
            this.was = was;
            this.line = line;
        }
    }

    /** The lines of a block run in the order they ran, as "9,10,11". Runs that took the same path share it. */
    String path() {
        StringBuilder path = new StringBuilder();
        for (Frame frame : frames) {
            path.append(path.length() == 0 ? "" : ",").append(frame.line);
        }
        return path.toString();
    }

    /**
     * What each line of a block run set. A line's report holds the values BEFORE that line runs, so a
     * change seen at one line was made by the line that ran before it.
     */
    List<Change> changes() {
        List<Change> all = new ArrayList<>();
        for (int i = 1; i < frames.size(); i++) {
            Map<String, String> before = new LinkedHashMap<>();
            for (String[] pair : pairs(frames.get(i - 1).values)) {
                before.put(pair[0], pair[1]);
            }
            for (String[] pair : pairs(frames.get(i).values)) {
                if (!"this".equals(pair[0]) && !pair[1].equals(before.get(pair[0]))) {
                    all.add(new Change(pair[0], pair[1], before.get(pair[0]), frames.get(i - 1).line));
                }
            }
        }
        return all;
    }

    /**
     * The value worth a second look: one that was given a value and then changed more than once in
     * the same run. Answers its changes in order, or an empty list.
     */
    List<Change> focal() {
        Map<String, List<Change>> byName = new LinkedHashMap<>();
        for (Change change : changes()) {
            byName.computeIfAbsent(change.name, key -> new ArrayList<>()).add(change);
        }
        List<Change> best = new ArrayList<>();
        for (List<Change> steps : byName.values()) {
            if (steps.size() >= 3 && steps.size() > best.size()) {
                best = steps;
            }
        }
        return best;
    }

    /**
     * Rows for the "changed in this run" table: line, name, value, what it was. For a block these are
     * the values each line set; otherwise the values at each place the capture has.
     */
    List<String[]> table() {
        List<String[]> rows = new ArrayList<>();
        if (block) {
            for (Change change : changes()) {
                rows.add(new String[] {"line " + change.line, change.name, change.value, change.was == null ? "" : "was " + change.was});
            }
            if (rows.isEmpty()) {
                for (String[] pair : pairs(frames.get(0).values)) {
                    rows.add(new String[] {"line " + frames.get(0).line, pair[0], pair[1], ""});
                }
            }
            return rows;
        }
        for (Frame frame : frames) {
            boolean first = true;
            for (String[] pair : pairs(frame.values)) {
                rows.add(new String[] {first ? frame.where : "", pair[0], pair[1], ""});
                first = false;
            }
            if (first) {
                rows.add(new String[] {frame.where, "", "no local variables", ""});
            }
        }
        return rows;
    }

    /** The row of {@link #table()} to draw attention to, or -1: where a value changed once more. */
    int focalRow() {
        List<Change> focal = focal();
        if (!block || focal.isEmpty()) {
            return -1;
        }
        Change last = focal.get(focal.size() - 1);
        List<Change> changes = changes();
        for (int row = 0; row < changes.size(); row++) {
            if (changes.get(row) == last || (changes.get(row).line == last.line && changes.get(row).name.equals(last.name))) {
                return row;
            }
        }
        return -1;
    }

    /** How this run's path differs from all the lines the watch has seen run: "All 9 lines ran", "Line 15 did not run". */
    String pathLabel(java.util.SortedSet<Integer> seen) {
        List<Integer> skipped = new ArrayList<>();
        for (int line : seen) {
            boolean ran = false;
            for (Frame frame : frames) {
                ran |= frame.line == line;
            }
            if (!ran) {
                skipped.add(line);
            }
        }
        if (skipped.isEmpty()) {
            return "All " + seen.size() + " lines ran";
        }
        StringBuilder text = new StringBuilder(skipped.size() == 1 ? "Line " : "Lines ");
        for (int i = 0; i < skipped.size(); i++) {
            text.append(i == 0 ? "" : i == skipped.size() - 1 ? " and " : ", ").append(skipped.get(i));
        }
        return text + " did not run";
    }

    boolean ran(int line) {
        for (Frame frame : frames) {
            if (frame.line == line) {
                return true;
            }
        }
        return false;
    }

    /** One line for the list. */
    String summary() {
        if (error != null) {
            return error;
        }
        if (block) {
            StringBuilder lines = new StringBuilder("ran lines ");
            for (int i = 0; i < frames.size(); i++) {
                lines.append(i == 0 ? "" : ", ").append(frames.get(i).line);
            }
            return lines.toString();
        }
        StringBuilder line = new StringBuilder();
        int shown = 0;
        for (String[] pair : pairs(frames.get(0).values)) {
            if ("this".equals(pair[0]) || shown == 4) {
                continue;
            }
            String value = pair[1].length() > 60 ? pair[1].substring(0, 60) + "…" : pair[1];
            line.append(line.length() == 0 ? "" : "    ").append(pair[0]).append(" = ").append(value);
            shown++;
        }
        return line.length() == 0 ? "no local variables on this line" : line.toString();
    }

    /**
     * Rows for the values table. For a block: each line that ran and what it set, with the value
     * that changed more than once called out. Otherwise: each place and the values there.
     */
    List<String[]> rows() {
        List<String[]> rows = new ArrayList<>();
        if (block) {
            List<Change> focal = focal();
            if (!focal.isEmpty()) {
                Change last = focal.get(focal.size() - 1);
                rows.add(new String[] {"look at line " + last.line, last.name + " changed " + (focal.size() - 1 == 2 ? "twice" : (focal.size() - 1) + " times")
                        + " in this run: " + last.was + " → " + last.value});
            }
            rows.add(new String[] {"arriving", ""});
            for (String[] pair : pairs(frames.get(0).values)) {
                if (!"this".equals(pair[0])) {
                    rows.add(new String[] {"    " + pair[0], pair[1]});
                }
            }
            List<Change> changes = changes();
            for (Frame frame : frames) {
                boolean any = false;
                for (Change change : changes) {
                    if (change.line == frame.line) {
                        rows.add(new String[] {any ? "" : "line " + frame.line, change.name + " = " + change.value + (change.was == null ? "" : "   (was " + change.was + ")")});
                        any = true;
                    }
                }
                if (!any) {
                    rows.add(new String[] {"line " + frame.line, ""});
                }
            }
            return rows;
        }
        for (Frame frame : frames) {
            rows.add(new String[] {"at " + frame.where, ""});
            for (String[] pair : pairs(frame.values)) {
                rows.add(new String[] {"    " + pair[0], pair[1]});
            }
        }
        return rows;
    }
}
