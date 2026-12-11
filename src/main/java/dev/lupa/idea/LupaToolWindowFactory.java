package dev.lupa.idea;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;

import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.DefaultListModel;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.JToggleButton;
import javax.swing.ListCellRenderer;
import javax.swing.ListSelectionModel;
import javax.swing.border.Border;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;

import com.google.gson.JsonObject;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.ex.CustomComponentAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.ui.JBColor;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBList;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTextField;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import com.intellij.ui.content.ContentManagerEvent;
import com.intellij.ui.content.ContentManagerListener;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;

/**
 * The Lupa tool window, laid out as designed: the watches on the left (yours, everyone's, or those in
 * the open file), the runs of the chosen watch in the middle grouped by the path they took, and what
 * changed in the chosen run on the right.
 */
public final class LupaToolWindowFactory implements ToolWindowFactory, DumbAware {

    private static final Color BRAND = LupaInline.BRAND;
    private static final Color VALUE = LupaInline.VALUE;
    // Not named ERROR: inside a Swing component that name already means something else.
    private static final Color ROSE = LupaInline.ERROR;
    private static final Color IDLE = new JBColor(new Color(0x9A9DA6), new Color(0x6E6A75));
    private static final Color MUTED = new JBColor(new Color(0x6F6B78), new Color(0xA79DB0));
    private static final Color CHOSEN = new JBColor(new Color(255, 107, 74, 46), new Color(255, 107, 74, 64));
    private static final Color HOT = new JBColor(new Color(255, 200, 87, 80), new Color(255, 200, 87, 56));

    @Override
    public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
        LupaWatches service = LupaWatches.of(project);

        // ---- the strip on top: which list, and where we are connected ----
        // Watches and Errors are the tool window's own tabs, beside its name; where we are connected
        // stands at the right end of that same row.
        boolean[] errorsOnly = {false};
        Connected connected = new Connected();

        // ---- left: watches ----
        JBLabel watchesTitle = new JBLabel("Watches");
        watchesTitle.setForeground(MUTED);
        watchesTitle.setBorder(header());
        JToggleButton mine = pill("Mine");
        JToggleButton everyone = pill("Everyone");
        JToggleButton thisFile = pill("This file");
        group(mine, everyone, thisFile);
        JBTextField search = new JBTextField(8);
        search.getEmptyText().setText("Search watches");
        search.setBorder(JBUI.Borders.empty(0, 8));
        search.setOpaque(false);
        search.setHorizontalAlignment(JBTextField.RIGHT);
        JPanel pills = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 4));
        pills.add(mine);
        pills.add(everyone);
        pills.add(thisFile);
        JPanel filters = new JPanel(new BorderLayout());
        filters.setBorder(JBUI.Borders.empty(2, 4));
        filters.add(pills, BorderLayout.WEST);
        filters.add(search, BorderLayout.CENTER);
        DefaultListModel<JsonObject> watchModel = new DefaultListModel<>();
        JBList<JsonObject> watchList = new JBList<>(watchModel);
        watchList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        watchList.setFixedCellHeight(JBUI.scale(30));
        watchList.setCellRenderer(new WatchRow());
        watchList.getEmptyText().setText("No watches here. Right-click a line, or select a block, and choose Watch with Lupa.");
        JBLabel others = new JBLabel(" ");
        others.setForeground(MUTED);
        others.setBorder(JBUI.Borders.empty(4, 8));
        Link stop = new Link("Stop");
        Link show = new Link("Go to the code");
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 4));
        actions.add(show);
        actions.add(stop);
        JPanel leftTop = new JPanel(new BorderLayout());
        leftTop.add(watchesTitle, BorderLayout.NORTH);
        leftTop.add(filters, BorderLayout.CENTER);
        JPanel leftBottom = new JPanel(new BorderLayout());
        leftBottom.add(others, BorderLayout.CENTER);
        leftBottom.add(actions, BorderLayout.EAST);
        JPanel left = new JPanel(new BorderLayout());
        left.add(leftTop, BorderLayout.NORTH);
        left.add(plain(new JBScrollPane(watchList)), BorderLayout.CENTER);
        left.add(leftBottom, BorderLayout.SOUTH);

        // ---- middle: runs ----
        JBLabel runsTitle = new JBLabel("Runs");
        runsTitle.setForeground(MUTED);
        runsTitle.setBorder(JBUI.Borders.empty(6, 10));
        JToggleButton byPath = pill("By path");
        JToggleButton latest = pill("Latest 200");
        group(byPath, latest);
        JPanel runsBar = new JPanel(new BorderLayout());
        JPanel modes = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 2));
        modes.add(byPath);
        modes.add(latest);
        runsBar.add(runsTitle, BorderLayout.CENTER);
        runsBar.add(modes, BorderLayout.EAST);
        runsBar.setBorder(underline());
        DefaultListModel<LupaCapture> runModel = new DefaultListModel<>();
        JBList<LupaCapture> runList = new JBList<>(runModel);
        runList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        runList.setFixedCellHeight(JBUI.scale(30));
        RunRow runRow = new RunRow();
        runList.setCellRenderer(runRow);
        runList.getEmptyText().setText("Nothing captured yet. It appears the moment the watched code runs.");
        JBLabel runsFoot = new JBLabel(" ");
        runsFoot.setForeground(MUTED);
        runsFoot.setBorder(JBUI.Borders.empty(4, 8));
        JPanel middle = new JPanel(new BorderLayout());
        middle.add(runsBar, BorderLayout.NORTH);
        middle.add(plain(new JBScrollPane(runList)), BorderLayout.CENTER);
        middle.add(runsFoot, BorderLayout.SOUTH);

        // ---- right: what changed in the chosen run ----
        JBLabel changedTitle = new JBLabel("Changed in this run");
        changedTitle.setForeground(MUTED);
        changedTitle.setBorder(header());
        DefaultTableModel valueModel = new DefaultTableModel(new String[] {"Line", "Name", "Value", "Was"}, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return false;
            }
        };
        JBTable valueTable = new JBTable(valueModel);
        valueTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        valueTable.setShowGrid(false);
        valueTable.setRowHeight(JBUI.scale(30));
        valueTable.setIntercellSpacing(new Dimension(0, 0));
        valueTable.setTableHeader(null);
        int[] focalRow = {-1};
        valueTable.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focus, int row, int column) {
                Component cell = super.getTableCellRendererComponent(table, value, selected, focus, row, column);
                boolean hot = row == focalRow[0];
                cell.setFont(table.getFont().deriveFont(column == 2 && hot ? Font.BOLD : Font.PLAIN));
                if (!selected) {
                    cell.setBackground(hot ? HOT : table.getBackground());
                    cell.setForeground(column == 2 ? VALUE : column == 1 ? table.getForeground() : MUTED);
                }
                if (cell instanceof JComponent) {
                    ((JComponent) cell).setToolTipText(value == null ? null : String.valueOf(value));
                    ((JComponent) cell).setBorder(JBUI.Borders.empty(0, 8));
                }
                return cell;
            }
        });
        valueTable.getColumnModel().getColumn(0).setPreferredWidth(90);
        valueTable.getColumnModel().getColumn(1).setPreferredWidth(130);
        valueTable.getColumnModel().getColumn(2).setPreferredWidth(320);
        valueTable.getColumnModel().getColumn(3).setPreferredWidth(140);
        valueTable.getEmptyText().setText("Choose a run to see what it changed.");
        JPanel right = new JPanel(new BorderLayout());
        right.add(changedTitle, BorderLayout.NORTH);
        right.add(plain(new JBScrollPane(valueTable)), BorderLayout.CENTER);

        OnePixelSplitter inner = new OnePixelSplitter(false, 0.5f);
        inner.setFirstComponent(middle);
        inner.setSecondComponent(right);
        OnePixelSplitter outer = new OnePixelSplitter(false, 0.34f);
        outer.setFirstComponent(left);
        outer.setSecondComponent(inner);
        JBLabel status = new JBLabel(" ");
        status.setBorder(JBUI.Borders.empty(2, 8));
        JPanel panel = new JPanel(new BorderLayout());
        panel.add(outer, BorderLayout.CENTER);
        panel.add(status, BorderLayout.SOUTH);
        JPanel watchesTab = new JPanel(new BorderLayout());
        JPanel errorsTab = new JPanel(new BorderLayout());
        watchesTab.add(panel, BorderLayout.CENTER);
        Content watchesContent = ContentFactory.getInstance().createContent(watchesTab, "Watches", false);
        Content errorsContent = ContentFactory.getInstance().createContent(errorsTab, "Errors", false);
        watchesContent.setCloseable(false);
        errorsContent.setCloseable(false);
        toolWindow.getContentManager().addContent(watchesContent);
        toolWindow.getContentManager().addContent(errorsContent);
        toolWindow.setTitleActions(java.util.Collections.singletonList(connected));

        String[] painted = {"", ""};

        // Fills the middle list for the chosen watch.
        Runnable fillRuns = () -> {
            JsonObject chosen = watchList.getSelectedValue();
            String only = chosen == null ? "" : LupaWatches.text(chosen, "id");
            List<LupaCapture> all = new ArrayList<>();
            for (LupaCapture capture : service.captures()) {
                if (only.equals(capture.watchId)) {
                    all.add(capture);
                }
            }
            boolean block = !all.isEmpty() && all.get(0).block;
            boolean grouped = block && byPath.isSelected();
            byPath.setVisible(block);
            latest.setVisible(block);
            List<LupaCapture> wanted = new ArrayList<>();
            Map<String, Integer> counts = new HashMap<>();
            SortedSet<Integer> seen = new TreeSet<>();
            for (LupaCapture capture : all) {
                for (LupaCapture.Frame frame : capture.frames) {
                    seen.add(frame.line);
                }
            }
            if (grouped) {
                // One row per path, most common first; a run in which a value changed twice stands for its path.
                Map<String, List<LupaCapture>> groups = new LinkedHashMap<>();
                for (LupaCapture capture : all) {
                    groups.computeIfAbsent(capture.path(), key -> new ArrayList<>()).add(capture);
                }
                List<List<LupaCapture>> ordered = new ArrayList<>(groups.values());
                ordered.sort((a, b) -> b.size() - a.size());
                for (List<LupaCapture> members : ordered) {
                    LupaCapture one = members.get(0);
                    for (LupaCapture capture : members) {
                        if (!capture.focal().isEmpty()) {
                            one = capture;
                            break;
                        }
                    }
                    wanted.add(one);
                    counts.put(one.key(), members.size());
                }
            } else {
                wanted.addAll(all.subList(0, Math.min(200, all.size())));
            }
            String what = chosen == null ? "Runs" : "exception".equals(LupaWatches.text(chosen, "kind")) ? "Errors caught in " + LupaWatches.shortName(LupaWatches.text(chosen, "class"))
                    : block ? "Runs through lines " + LupaWatches.text(chosen, "line") + "–" + LupaWatches.endLine(chosen) + (grouped ? ", by path" : "")
                    : "Captures at " + LupaWatches.title(chosen);
            runsTitle.setText(what);
            runsFoot.setText(all.isEmpty() ? " " : all.size() + (block ? (all.size() == 1 ? " run" : " runs") : (all.size() == 1 ? " capture" : " captures"))
                    + (grouped ? " on " + wanted.size() + (wanted.size() == 1 ? " path" : " paths") : "") + " \u00b7 the latest kept in the list");
            String signature = only + "|" + grouped + "|" + all.size() + (wanted.isEmpty() ? "" : wanted.get(0).key());
            if (signature.equals(painted[1])) {
                return;
            }
            painted[1] = signature;
            LupaCapture before = runList.getSelectedValue();
            String keep = before == null ? null : before.key();
            runRow.counts = counts;
            runRow.seen = seen;
            runModel.clear();
            for (LupaCapture capture : wanted) {
                runModel.addElement(capture);
            }
            for (int row = 0; row < runModel.size(); row++) {
                if (runModel.get(row).key().equals(keep)) {
                    runList.setSelectedIndex(row);
                }
            }
            if (runList.getSelectedIndex() < 0 && !runModel.isEmpty()) {
                int best = 0;
                for (int row = 0; row < runModel.size(); row++) {
                    if (!runModel.get(row).focal().isEmpty()) {
                        best = row;
                        break;
                    }
                }
                runList.setSelectedIndex(best);
            }
            if (runModel.isEmpty()) {
                valueModel.setRowCount(0);
                service.showRun(null);
            }
        };

        runList.addListSelectionListener(event -> {
            if (event.getValueIsAdjusting()) {
                return;
            }
            LupaCapture capture = runList.getSelectedValue();
            valueModel.setRowCount(0);
            focalRow[0] = capture == null ? -1 : capture.focalRow();
            if (capture != null) {
                for (String[] row : capture.table()) {
                    valueModel.addRow(row);
                }
                changedTitle.setText(capture.error != null ? capture.error : capture.block ? "Changed in the run at " + clock(capture.time) : "Values at " + clock(capture.time));
            } else {
                changedTitle.setText("Changed in this run");
            }
            // The same run, laid over the code in the editor.
            service.showRun(capture);
        });
        watchList.addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) {
                painted[1] = "";
                fillRuns.run();
            }
        });
        Runnable regroup = () -> {
            painted[1] = "";
            fillRuns.run();
        };
        byPath.addActionListener(event -> regroup.run());
        latest.addActionListener(event -> regroup.run());

        stop.onClick(() -> {
            JsonObject watch = watchList.getSelectedValue();
            if (watch != null) {
                service.stop(LupaWatches.text(watch, "id"));
            }
        });
        Runnable open = () -> {
            JsonObject watch = watchList.getSelectedValue();
            if (watch != null) {
                goTo(project, watch);
            }
        };
        show.onClick(open);
        watchList.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2) {
                    open.run();
                }
            }
        });

        // Draws the left list again from what the service holds and the filters chosen.
        Runnable fillWatches = () -> {
            List<JsonObject> everyones = new ArrayList<>(service.watches());
            java.util.Collections.reverse(everyones);
            Set<String> here = new HashSet<>();
            try {
                Editor editor = FileEditorManager.getInstance(project).getSelectedTextEditor();
                if (editor != null) {
                    here = service.classesIn(editor);
                }
            } catch (RuntimeException notNow) {
                here = new HashSet<>();
            }
            String wantedText = search.getText().trim().toLowerCase();
            List<JsonObject> shown = new ArrayList<>();
            int mineCount = 0;
            int hereCount = 0;
            int capturing = 0;
            Set<String> people = new HashSet<>();
            for (JsonObject watch : everyones) {
                boolean own = LupaWatches.mine(watch);
                boolean inFile = here.contains(LupaWatches.text(watch, "class"));
                boolean errors = "exception".equals(LupaWatches.text(watch, "kind"));
                mineCount += own ? 1 : 0;
                hereCount += inFile ? 1 : 0;
                capturing += !LupaWatches.finished(watch) && watch.has("hits") && watch.get("hits").getAsLong() > 0 ? 1 : 0;
                people.add(LupaWatches.text(watch, "createdBy"));
                boolean whose = everyone.isSelected() || (thisFile.isSelected() ? inFile : own);
                boolean kind = !errorsOnly[0] || errors;
                boolean found = wantedText.isEmpty() || (LupaWatches.title(watch) + " " + LupaWatches.text(watch, "class") + " " + LupaWatches.text(watch, "createdBy")).toLowerCase().contains(wantedText);
                if (whose && kind && found) {
                    shown.add(watch);
                }
            }
            String app = LupaSettings.get().getState().app;
            watchesTitle.setText((errorsOnly[0] ? "Errors" : "Watches") + " \u00b7 " + count(everyones.size()) + " in " + app + ", " + count(capturing) + " capturing");
            mine.setText("Mine " + count(mineCount));
            everyone.setText("Everyone " + count(everyones.size()));
            thisFile.setText("This file " + count(hereCount));
            pills.revalidate();
            others.setText(shown.size() < everyones.size() ? count(everyones.size() - shown.size()) + " more from " + people.size() + (people.size() == 1 ? " person" : " people") : " ");
            connected.show(app + (service.running() < 0 ? "" : " \u00b7 " + (service.running() == 0 ? "none running" : service.running() + " running")));
            StringBuilder signature = new StringBuilder();
            for (JsonObject watch : shown) {
                signature.append(LupaWatches.text(watch, "id")).append(LupaWatches.status(watch)).append(LupaWatches.text(watch, "hits")).append(LupaWatches.left(watch)).append(';');
            }
            if (!signature.toString().equals(painted[0])) {
                painted[0] = signature.toString();
                JsonObject before = watchList.getSelectedValue();
                String keep = before == null ? "" : LupaWatches.text(before, "id");
                watchModel.clear();
                int select = shown.isEmpty() ? -1 : 0;
                for (int row = 0; row < shown.size(); row++) {
                    watchModel.addElement(shown.get(row));
                    if (LupaWatches.text(shown.get(row), "id").equals(keep)) {
                        select = row;
                    }
                }
                if (select >= 0) {
                    watchList.setSelectedIndex(select);
                }
            }
            fillRuns.run();
            String state = !service.problem().isEmpty() ? service.problem()
                    : everyones.isEmpty() ? "Nothing is watched. Right-click a line of Java code, or select a block, and choose Watch with Lupa." : " ";
            status.setText(service.lastAction().isEmpty() ? state : state + "   Last action: " + service.lastAction());
        };
        toolWindow.getContentManager().addContentManagerListener(new ContentManagerListener() {
            @Override
            public void selectionChanged(@NotNull ContentManagerEvent event) {
                // One board serves both tabs: it moves under the tab that is chosen.
                boolean errors = toolWindow.getContentManager().getSelectedContent() == errorsContent;
                JPanel home = errors ? errorsTab : watchesTab;
                if (panel.getParent() != home) {
                    home.add(panel, BorderLayout.CENTER);
                    watchesTab.revalidate();
                    errorsTab.revalidate();
                    home.repaint();
                }
                if (errorsOnly[0] != errors) {
                    errorsOnly[0] = errors;
                    painted[0] = "";
                    fillWatches.run();
                }
            }
        });
        for (JToggleButton filter : new JToggleButton[] {mine, everyone, thisFile}) {
            filter.addActionListener(event -> {
                painted[0] = "";
                fillWatches.run();
            });
        }
        search.addActionListener(event -> {
            painted[0] = "";
            fillWatches.run();
        });

        service.listen(() -> {
            service.capturesWanted = toolWindow.isVisible();
            fillWatches.run();
        });
        service.capturesWanted = true;
        service.refreshSoon();
    }

    private static JToggleButton pill(String text) {
        return new Pill(text);
    }

    private static JBScrollPane plain(JBScrollPane pane) {
        pane.setBorder(BorderFactory.createEmptyBorder());
        pane.setViewportBorder(BorderFactory.createEmptyBorder());
        return pane;
    }

    /** 1284 as "1,284". */
    private static String count(long number) {
        return String.format(java.util.Locale.US, "%,d", number);
    }

    private static Border underline() {
        return BorderFactory.createMatteBorder(0, 0, 1, 0, JBColor.border());
    }

    /** The heading of a column: room around the words and a hairline under them. */
    private static Border header() {
        return BorderFactory.createCompoundBorder(underline(), JBUI.Borders.empty(6, 10));
    }

    /** Where we are connected, shown at the right end of the tool window's title row. */
    private static final class Connected extends AnAction implements CustomComponentAction, DumbAware {
        private String text = " ";
        private JBLabel label;

        void show(String text) {
            this.text = text;
            if (label != null) {
                label.setText(text);
            }
        }

        @Override
        public @NotNull JComponent createCustomComponent(@NotNull Presentation presentation, @NotNull String place) {
            label = new JBLabel(text);
            label.setForeground(MUTED);
            label.setBorder(JBUI.Borders.empty(0, 8));
            return label;
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.BGT;
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent event) {
            // Only words: nothing to do.
        }
    }

    /** Quiet words that act when clicked. */
    private static final class Link extends JBLabel {
        Link(String text) {
            super(text);
            setForeground(MUTED);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        }

        void onClick(Runnable action) {
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent event) {
                    action.run();
                }
            });
        }
    }

    /** A rounded choice: filled with the brand colour when it is the chosen one, outlined otherwise. */
    private static final class Pill extends JToggleButton {
        Pill(String text) {
            super(text);
            setFocusable(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setOpaque(false);
            setMargin(JBUI.insets(2, 10));
        }

        @Override
        public Dimension getPreferredSize() {
            FontMetrics metrics = getFontMetrics(getFont());
            return new Dimension(metrics.stringWidth(getText()) + JBUI.scale(24), JBUI.scale(24));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            int arc = getHeight();
            if (isSelected()) {
                g.setColor(BRAND);
                g.fillRoundRect(0, 0, getWidth(), getHeight(), arc, arc);
            } else {
                g.setColor(MUTED);
                g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, arc, arc);
            }
            g.setFont(getFont().deriveFont(isSelected() ? Font.BOLD : Font.PLAIN));
            FontMetrics metrics = g.getFontMetrics();
            g.setColor(isSelected() ? Color.WHITE : getForeground());
            g.drawString(getText(), (getWidth() - metrics.stringWidth(getText())) / 2, (getHeight() + metrics.getAscent() - metrics.getDescent()) / 2);
            g.dispose();
        }
    }

    private static void group(JToggleButton... buttons) {
        ButtonGroup group = new ButtonGroup();
        for (JToggleButton button : buttons) {
            group.add(button);
        }
        buttons[0].setSelected(true);
    }

    /** "2026-12-10T22:05:49.9Z" as the time of day here. */
    private static String clock(String time) {
        try {
            return Instant.parse(time).atZone(ZoneId.systemDefault()).toLocalTime().withNano(0).toString();
        } catch (RuntimeException notATime) {
            return time;
        }
    }

    private static void goTo(Project project, JsonObject watch) {
        if (DumbService.isDumb(project)) {
            return;
        }
        String name = LupaWatches.text(watch, "class").replace('$', '.');
        PsiClass found = JavaPsiFacade.getInstance(project).findClass(name, GlobalSearchScope.allScope(project));
        VirtualFile file = found == null || found.getContainingFile() == null ? null : found.getContainingFile().getVirtualFile();
        if (file == null) {
            return;
        }
        int line = watch.has("line") ? Math.max(0, watch.get("line").getAsInt() - 1) : 0;
        new OpenFileDescriptor(project, file, line, 0).navigate(true);
    }

    /** Shared drawing for the two lists: a row with something on the left and a quieter note on the right. */
    private abstract static class Row<T> extends JComponent implements ListCellRenderer<T> {
        protected T value;
        protected boolean chosen;
        protected JList<? extends T> list;

        @Override
        public Component getListCellRendererComponent(JList<? extends T> list, T value, int index, boolean selected, boolean focus) {
            this.list = list;
            this.value = value;
            this.chosen = selected;
            return this;
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(JBUI.scale(200), JBUI.scale(30));
        }

        /** The width that can be seen: a list can be wider than the pane it sits in. */
        protected int wide() {
            int visible = list == null ? 0 : list.getVisibleRect().width;
            return visible > 0 ? Math.min(getWidth(), visible) : getWidth();
        }

        protected Graphics2D begin(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(list.getBackground());
            g.fillRect(0, 0, getWidth(), getHeight());
            if (chosen) {
                g.setColor(CHOSEN);
                g.fillRect(0, 0, getWidth(), getHeight());
            }
            g.setFont(list.getFont());
            return g;
        }

        /** Draws text cut to a width, and answers the width it used. */
        protected int text(Graphics2D g, String text, int x, int width, Color color) {
            FontMetrics metrics = g.getFontMetrics();
            String shown = text;
            while (shown.length() > 1 && metrics.stringWidth(shown) > width) {
                shown = shown.substring(0, shown.length() - 2) + "…";
            }
            g.setColor(color);
            g.drawString(shown, x, (getHeight() + metrics.getAscent() - metrics.getDescent()) / 2);
            return metrics.stringWidth(shown);
        }
    }

    /** A watch: a dot in its kind's colour, its title, and on the right how much it captured and how long it has left. */
    private static final class WatchRow extends Row<JsonObject> {
        @Override
        protected void paintComponent(Graphics graphics) {
            if (value == null || list == null) {
                return;
            }
            Graphics2D g = begin(graphics);
            boolean finished = LupaWatches.finished(value);
            boolean broken = LupaWatches.broken(value);
            boolean errors = "exception".equals(LupaWatches.text(value, "kind"));
            boolean block = LupaWatches.endLine(value) > 0;
            Color dot = finished ? IDLE : broken || errors ? ROSE : block ? BRAND : VALUE;
            int size = JBUI.scale(8);
            int x = JBUI.scale(10);
            g.setColor(dot);
            if (finished) {
                g.drawOval(x, (getHeight() - size) / 2, size, size);
            } else {
                g.fillOval(x, (getHeight() - size) / 2, size, size);
            }
            String hits = value.has("hits") ? count(value.get("hits").getAsLong()) : "0";
            String status = LupaWatches.status(value);
            String note = finished ? "finished \u00b7 " + hits + (block ? " lines" : errors ? " errors" : " captures")
                    : broken || status.startsWith("waiting") || status.startsWith("being") ? status
                    : status.startsWith("ready") ? "not run yet \u00b7 " + LupaWatches.left(value)
                    : hits + (block ? " lines" : errors ? " errors" : " captures") + " \u00b7 " + LupaWatches.left(value);
            if (note.endsWith(" \u00b7 ")) {
                note = note.substring(0, note.length() - 3);
            }
            FontMetrics metrics = g.getFontMetrics();
            int width = wide();
            int noteWidth = Math.min(metrics.stringWidth(note), width / 2);
            text(g, note, width - noteWidth - JBUI.scale(10), noteWidth, broken ? ROSE : MUTED);
            g.setFont(list.getFont());
            text(g, LupaWatches.title(value), x + size + JBUI.scale(10), width - noteWidth - x - size - JBUI.scale(32), finished ? MUTED : list.getForeground());
            g.dispose();
        }
    }

    /**
     * A run, or a group of runs that took the same path: a strip with one cell per line the watch has
     * seen run (filled when this run ran it), what that means in words, and on the right the count or the time.
     */
    private static final class RunRow extends Row<LupaCapture> {
        Map<String, Integer> counts = new HashMap<>();
        SortedSet<Integer> seen = new TreeSet<>();

        @Override
        protected void paintComponent(Graphics graphics) {
            if (value == null || list == null) {
                return;
            }
            Graphics2D g = begin(graphics);
            int x = JBUI.scale(10);
            Integer same = counts.get(value.key());
            String right = same != null ? count(same) + (same == 1 ? " run" : " runs") : clock(value.time);
            FontMetrics metrics = g.getFontMetrics();
            int rightWidth = metrics.stringWidth(right);
            text(g, right, wide() - rightWidth - JBUI.scale(10), rightWidth, MUTED);
            int room = wide() - rightWidth - JBUI.scale(30);
            if (value.block) {
                int cell = JBUI.scale(8);
                int gap = JBUI.scale(3);
                int y = (getHeight() - cell) / 2;
                for (int line : seen) {
                    if (x + cell > room / 2) {
                        break;
                    }
                    g.setColor(BRAND);
                    if (value.ran(line)) {
                        g.fillRoundRect(x, y, cell, cell, 3, 3);
                    } else {
                        g.setColor(MUTED);
                        g.drawRoundRect(x, y, cell - 1, cell - 1, 3, 3);
                    }
                    x += cell + gap;
                }
                x += JBUI.scale(8);
                int used = text(g, value.pathLabel(seen), x, room - x, list.getForeground());
                if (!value.focal().isEmpty()) {
                    g.setFont(list.getFont().deriveFont(Font.BOLD));
                    text(g, "a value changed twice", x + used + JBUI.scale(12), room - x - used - JBUI.scale(12), VALUE);
                }
            } else {
                text(g, value.summary(), x, room - x, value.error != null ? ROSE : VALUE);
            }
            g.dispose();
        }
    }
}
