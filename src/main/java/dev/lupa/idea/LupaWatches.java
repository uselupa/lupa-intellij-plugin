package dev.lupa.idea;

import java.awt.Color;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import javax.swing.Icon;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.markup.GutterIconRenderer;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.HighlighterTargetArea;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.IconLoader;
import com.intellij.openapi.util.Key;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.util.ClassUtil;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.ui.JBColor;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * What is being watched in the chosen application, kept fresh every few seconds. The tool window
 * shows it as lists; open editors show it as marks next to the watched lines.
 */
@Service(Service.Level.PROJECT)
public final class LupaWatches implements Disposable {

    private static final Key<List<RangeHighlighter>> MARKS = Key.create("lupa.marks");
    private static final Key<String> PAINTED = Key.create("lupa.painted");
    private static final Icon MARK = IconLoader.getIcon("/icons/lupaMark.svg", LupaWatches.class);
    private static final Icon MARK_PROBLEM = IconLoader.getIcon("/icons/lupaMarkProblem.svg", LupaWatches.class);
    private static final Color STRIPE = new JBColor(new Color(0x12A594), new Color(0x2FD3B9));
    private static final Color STRIPE_PROBLEM = new JBColor(new Color(0xC77A14), new Color(0xF2A93B));

    private final Project project;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final Object polling = new Object();
    private ScheduledFuture<?> timer;

    private volatile List<JsonObject> watches = new ArrayList<>();
    private volatile List<LupaCapture> captures = new ArrayList<>();
    private volatile String problem = "";
    private volatile int running = -1;
    /** What the last action did, kept on screen: a balloon is easy to miss. */
    private volatile String lastAction = "";
    /** Captured values are read only while somebody is looking at them: every read is recorded on the server. */
    volatile boolean capturesWanted;

    public LupaWatches(Project project) {
        this.project = project;
    }

    public static LupaWatches of(Project project) {
        return project.getService(LupaWatches.class);
    }

    public List<JsonObject> watches() { return watches; }
    public List<LupaCapture> captures() { return captures; }
    public String problem() { return problem; }
    /** Copies of the application running now; -1 when not known. */
    public int running() { return running; }
    public String lastAction() { return lastAction; }

    public void lastAction(String text) {
        lastAction = java.time.LocalTime.now().withNano(0) + "  " + text;
    }

    /** The listener is called on the event thread after every refresh. */
    public void listen(Runnable listener) {
        listeners.add(listener);
    }

    public synchronized void start() {
        if (timer == null) {
            timer = AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay(this::poll, 0, 4, TimeUnit.SECONDS);
        }
    }

    public void refreshSoon() {
        start();
        AppExecutorUtil.getAppExecutorService().execute(this::poll);
    }

    @Override
    public synchronized void dispose() {
        if (timer != null) {
            timer.cancel(false);
            timer = null;
        }
    }

    private void poll() {
        if (project.isDisposed()) {
            return;
        }
        // Its own lock: a slow server must never make the event thread wait in start().
        synchronized (polling) {
            load();
        }
        ApplicationManager.getApplication().invokeLater(() -> {
            if (project.isDisposed()) {
                return;
            }
            paintAll();
            for (Runnable listener : listeners) {
                listener.run();
            }
        });
    }

    private void load() {
        try {
            if (!LupaClient.configured()) {
                problem = "Set the server and the application in Settings | Tools | Lupa.";
                watches = new ArrayList<>();
                captures = new ArrayList<>();
            } else {
                String app = LupaSettings.get().getState().app;
                List<JsonObject> found = new ArrayList<>();
                for (JsonElement element : LupaClient.watches()) {
                    JsonObject watch = element.getAsJsonObject();
                    if (app.equals(text(watch, "app"))) {
                        found.add(watch);
                    }
                }
                watches = found;
                running = LupaClient.running();
                announce(found);
                if (capturesWanted) {
                    captures = loadCaptures(found);
                }
                problem = "";
            }
        } catch (IOException | RuntimeException failure) {
            problem = "Lupa: " + failure.getMessage();
        }
    }

    private final java.util.Map<String, Long> seenHits = new java.util.HashMap<>();

    /** Says so, once, when a watch captures its first values or turns out to have a problem. */
    private void announce(List<JsonObject> found) {
        for (JsonObject watch : found) {
            String id = text(watch, "id");
            long hits = watch.has("hits") ? watch.get("hits").getAsLong() : 0;
            long now = broken(watch) ? -1 : hits;
            Long before = seenHits.put(id, now);
            if (before == null) {
                continue; // already there when the IDE started looking
            }
            if (before == 0 && now > 0) {
                LupaActions.say(project, title(watch) + " captured its first values. See Captures in the Lupa window.", NotificationType.INFORMATION);
            } else if (before >= 0 && now == -1) {
                lastAction(title(watch) + ": " + status(watch) + (note(watch).isEmpty() ? "" : " (" + note(watch) + ")"));
                LupaActions.say(project, title(watch) + ": " + status(watch) + ". " + note(watch), NotificationType.WARNING);
            }
        }
    }

    /** Reads what the watches captured and puts it together the way people read it, newest first. */
    private static List<LupaCapture> loadCaptures(List<JsonObject> found) throws IOException {
        List<LupaCapture> all = new ArrayList<>();
        for (JsonObject watch : found) {
            if (!watch.has("hits") || watch.get("hits").getAsLong() == 0) {
                continue;
            }
            String id = text(watch, "id");
            boolean errors = "exception".equals(text(watch, "kind"));
            boolean block = endLine(watch) > 0;
            LupaCapture last = null;
            for (JsonElement captured : LupaClient.captures(id)) {
                JsonObject event = captured.getAsJsonObject();
                String time = text(event, "time");
                String agent = text(event, "agent");
                String where = text(event, "location");
                String values = text(event, "text");
                if (errors) {
                    // An error arrives once for every method it passed through: one capture, several places.
                    int bar = values.indexOf(" | ");
                    String what = bar < 0 ? values : values.substring(0, bar);
                    LupaCapture.Frame frame = new LupaCapture.Frame(where, bar < 0 ? "" : values.substring(bar + 3));
                    if (last != null && last.agent.equals(agent) && what.equals(last.error) && near(last.time, time)) {
                        last.frames.add(frame);
                        continue;
                    }
                    last = new LupaCapture(id, title(watch), agent, time, what, false);
                    last.className = text(watch, "class");
                    last.firstTime = time;
                    last.frames.add(frame);
                    all.add(last);
                } else if (block) {
                    // A block reports once per line: one run through it is one capture, read line by line.
                    LupaCapture.Frame frame = new LupaCapture.Frame(where, values);
                    if (last != null && last.agent.equals(agent) && frame.line > last.frames.get(last.frames.size() - 1).line && near(last.time, time)) {
                        last.frames.add(frame);
                        last.time = time;
                        continue;
                    }
                    last = new LupaCapture(id, title(watch), agent, time, null, true);
                    last.className = text(watch, "class");
                    last.firstTime = time;
                    last.frames.add(frame);
                    all.add(last);
                } else {
                    LupaCapture single = new LupaCapture(id, title(watch), agent, time, null, false);
                    single.className = text(watch, "class");
                    single.firstTime = time;
                    single.frames.add(new LupaCapture.Frame(where, values));
                    all.add(single);
                }
            }
        }
        all.sort((a, b) -> b.time.compareTo(a.time));
        return all;
    }

    private static boolean near(String earlier, String later) {
        try {
            return Math.abs(java.time.Duration.between(java.time.Instant.parse(earlier), java.time.Instant.parse(later)).toMillis()) < 2000;
        } catch (RuntimeException notATime) {
            return false;
        }
    }

    // ---- reading a watch ----

    static String text(JsonObject object, String name) {
        JsonElement value = object.get(name);
        return value == null || value.isJsonNull() ? "" : value.getAsString();
    }

    static String shortName(String className) {
        return className.substring(className.lastIndexOf('.') + 1);
    }

    static String title(JsonObject watch) {
        String name = shortName(text(watch, "class"));
        if ("exception".equals(text(watch, "kind"))) {
            return "Errors in " + name;
        }
        int end = endLine(watch);
        String label = text(watch, "label");
        return end > 0 ? name + ", lines " + text(watch, "line") + "–" + end : !label.isEmpty() ? name + "." + label : name + ", line " + text(watch, "line");
    }

    /** Last line of a block watch, or 0 for a watch on one line. */
    static int endLine(JsonObject watch) {
        try {
            int line = watch.has("line") ? watch.get("line").getAsInt() : 0;
            int end = watch.has("endLine") ? watch.get("endLine").getAsInt() : 0;
            return end > line ? end : 0;
        } catch (RuntimeException notANumber) {
            return 0;
        }
    }

    private static List<JsonObject> agents(JsonObject watch) {
        List<JsonObject> list = new ArrayList<>();
        if (watch.has("agents") && watch.get("agents").isJsonArray()) {
            for (JsonElement agent : watch.getAsJsonArray("agents")) {
                list.add(agent.getAsJsonObject());
            }
        }
        return list;
    }

    /** How long the watch still runs, as "9 min left"; empty when it is over or not known. */
    static String left(JsonObject watch) {
        try {
            long seconds = java.time.Duration.between(java.time.Instant.now(), java.time.Instant.parse(text(watch, "expiresAt"))).getSeconds();
            return seconds <= 0 ? "" : seconds >= 90 ? Math.round(seconds / 60.0) + " min left" : seconds + " s left";
        } catch (RuntimeException notATime) {
            return "";
        }
    }

    /** Whether the signed-in person started this watch. With a token and no name, every watch counts. */
    static boolean mine(JsonObject watch) {
        String name = LupaSettings.get().getState().name;
        return name.isBlank() || name.equals(text(watch, "createdBy"));
    }

    static boolean finished(JsonObject watch) {
        return "EXPIRED".equals(text(watch, "status"));
    }

    static boolean broken(JsonObject watch) {
        for (JsonObject agent : agents(watch)) {
            String status = text(agent, "status");
            if ("LINE_NOT_FOUND".equals(status) || "FAILED".equals(status)) {
                return true;
            }
        }
        return false;
    }

    /** One or two words for the Status column. */
    static String status(JsonObject watch) {
        if (finished(watch)) {
            return "finished";
        }
        List<JsonObject> agents = agents(watch);
        if (agents.isEmpty()) {
            return "being sent";
        }
        boolean waiting = false;
        for (JsonObject agent : agents) {
            String status = text(agent, "status");
            if ("LINE_NOT_FOUND".equals(status)) {
                return "no code on that line";
            }
            if ("FAILED".equals(status)) {
                return "could not be applied";
            }
            waiting |= "PENDING".equals(status);
        }
        long hits = watch.has("hits") ? watch.get("hits").getAsLong() : 0;
        return waiting && hits == 0 ? "waiting: class not used yet" : hits == 0 ? "ready: the line has not run yet" : "watching";
    }

    /** What the application said about the watch, if anything. */
    static String note(JsonObject watch) {
        for (JsonObject agent : agents(watch)) {
            String note = text(agent, "note");
            if (!note.isEmpty()) {
                return note;
            }
        }
        return "";
    }

    // ---- marks next to watched lines ----

    /** Call on the event thread. */
    void paintAll() {
        for (Editor editor : EditorFactory.getInstance().getAllEditors()) {
            if (editor.getProject() == project && !editor.isDisposed()) {
                paint(editor);
            }
        }
    }

    private volatile LupaCapture shownRun;

    /** Writes this run's values into the open editors of its class; null takes them away. Call on the event thread. */
    void showRun(LupaCapture run) {
        shownRun = run;
        paintAll();
    }

    /** The classes declared in the file an editor shows, as the running application names them. Call on the event thread. */
    Set<String> classesIn(Editor editor) {
        Set<String> names = new HashSet<>();
        Document document = editor.getDocument();
        ReadAction.run(() -> {
            PsiFile file = PsiDocumentManager.getInstance(project).getPsiFile(document);
            if (file != null) {
                for (PsiClass psiClass : PsiTreeUtil.findChildrenOfType(file, PsiClass.class)) {
                    String name = ClassUtil.getJVMClassName(psiClass);
                    if (name != null) {
                        names.add(name);
                    }
                }
            }
        });
        return names;
    }

    /** Call on the event thread. */
    void paint(Editor editor) {
        Document document = editor.getDocument();
        Set<String> names;
        try {
            names = classesIn(editor);
        } catch (RuntimeException unreadable) {
            return; // the file cannot be read right now; the next refresh tries again
        }
        try {
            LupaCapture run = shownRun;
            LupaInline.apply(editor, run != null && names.contains(run.className) ? run : null);
        } catch (RuntimeException failure) {
            // values beside the code are a convenience; the tool window still has them
        }
        List<JsonObject> here = new ArrayList<>();
        StringBuilder signature = new StringBuilder();
        for (JsonObject watch : watches) {
            if ("line".equals(text(watch, "kind")) && !finished(watch) && names.contains(text(watch, "class"))) {
                here.add(watch);
                signature.append(text(watch, "id")).append(':').append(text(watch, "line")).append('-').append(endLine(watch)).append(':')
                        .append(status(watch)).append(':').append(text(watch, "hits")).append(';');
            }
        }
        if (signature.toString().equals(editor.getUserData(PAINTED))) {
            return;
        }
        List<RangeHighlighter> old = editor.getUserData(MARKS);
        if (old != null) {
            for (RangeHighlighter mark : old) {
                editor.getMarkupModel().removeHighlighter(mark);
            }
        }
        List<RangeHighlighter> marks = new ArrayList<>();
        for (JsonObject watch : here) {
            int line = watch.has("line") ? watch.get("line").getAsInt() - 1 : -1;
            if (line < 0 || line >= document.getLineCount()) {
                continue;
            }
            int last = Math.min(endLine(watch) - 1, document.getLineCount() - 1);
            if (last > line) {
                // A block: a coloured stripe beside all of its lines, so it reads as one thing.
                RangeHighlighter block = editor.getMarkupModel().addRangeHighlighter(document.getLineStartOffset(line),
                        document.getLineEndOffset(last), HighlighterLayer.ADDITIONAL_SYNTAX, null, HighlighterTargetArea.LINES_IN_RANGE);
                boolean bad = broken(watch);
                block.setLineMarkerRenderer((painted, graphics, area) -> {
                    graphics.setColor(bad ? STRIPE_PROBLEM : STRIPE);
                    graphics.fillRect(area.x, area.y, JBUI.scale(3), area.height);
                });
                marks.add(block);
            }
            RangeHighlighter mark = editor.getMarkupModel().addLineHighlighter(line, HighlighterLayer.ADDITIONAL_SYNTAX, null);
            mark.setGutterIconRenderer(new Mark(text(watch, "id"), broken(watch),
                    "Lupa: " + status(watch) + ", captured " + text(watch, "hits") + (note(watch).isEmpty() ? "" : " (" + note(watch) + ")")
                            + ". Click to stop."));
            marks.add(mark);
        }
        editor.putUserData(MARKS, marks);
        editor.putUserData(PAINTED, signature.toString());
    }

    void stop(String watchId) {
        AppExecutorUtil.getAppExecutorService().execute(() -> {
            try {
                LupaClient.stop(watchId);
            } catch (IOException failure) {
                lastAction("Could not stop it: " + failure.getMessage());
                LupaActions.say(project, "Could not stop it: " + failure.getMessage(), NotificationType.ERROR);
            }
            poll();
        });
    }

    /** The mark in the gutter next to a watched line. A click stops the watch. */
    private final class Mark extends GutterIconRenderer {

        private final String watchId;
        private final boolean broken;
        private final String tooltip;

        Mark(String watchId, boolean broken, String tooltip) {
            this.watchId = watchId;
            this.broken = broken;
            this.tooltip = tooltip;
        }

        @Override
        public @NotNull Icon getIcon() {
            return broken ? MARK_PROBLEM : MARK;
        }

        @Override
        public @Nullable String getTooltipText() {
            return tooltip;
        }

        @Override
        public boolean isNavigateAction() {
            return true;
        }

        @Override
        public @Nullable AnAction getClickAction() {
            return new AnAction() {
                @Override
                public void actionPerformed(@NotNull AnActionEvent event) {
                    stop(watchId);
                }
            };
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Mark && ((Mark) other).watchId.equals(watchId) && ((Mark) other).broken == broken
                    && ((Mark) other).tooltip.equals(tooltip);
        }

        @Override
        public int hashCode() {
            return watchId.hashCode();
        }
    }
}
