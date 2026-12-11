package dev.lupa.idea;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorCustomElementRenderer;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.editor.colors.EditorFontType;
import com.intellij.openapi.editor.markup.HighlighterLayer;
import com.intellij.openapi.editor.markup.RangeHighlighter;
import com.intellij.openapi.editor.markup.TextAttributes;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.ui.JBColor;
import com.intellij.util.ui.JBUI;
import org.jetbrains.annotations.NotNull;

/**
 * Lays a run over the code in the editor, the way the web screen does: the lines that ran are
 * tinted and joined by a path beside the line numbers, each value sits in a pill at the end of the
 * line that set it, and the line where a value changed once more stands out. Nothing in the file
 * is changed.
 */
final class LupaInline {

    private static final Key<List<Inlay<?>>> SHOWN = Key.create("lupa.inline");
    private static final Key<List<RangeHighlighter>> LINES = Key.create("lupa.inline.lines");
    private static final Key<String> SHOWN_FOR = Key.create("lupa.inline.for");
    static final Color BRAND = new JBColor(new Color(0xC2410C), new Color(0xFF6B4A));
    static final Color VALUE = new JBColor(new Color(0x9A6700), new Color(0xFFC857));
    static final Color ERROR = new JBColor(new Color(0xC81E5B), new Color(0xFF5C93));
    private static final Color RAN_BACK = new JBColor(new Color(255, 107, 74, 22), new Color(255, 107, 74, 26));
    private static final Color HOT_BACK = new JBColor(new Color(255, 200, 87, 70), new Color(255, 200, 87, 48));
    private static final Color PILL = new JBColor(new Color(255, 200, 87, 60), new Color(255, 200, 87, 40));
    private static final Color ERROR_PILL = new JBColor(new Color(255, 92, 147, 50), new Color(255, 92, 147, 44));
    private static final Color WAS = new JBColor(new Color(0x7A7480), new Color(0xC3AAC2));

    private LupaInline() {
    }

    /** One pill: a name, its value, and what the value was before. */
    private static final class Piece {
        final String name;
        final String value;
        final String was;
        final boolean error;

        Piece(String name, String value, String was, boolean error) {
            this.name = name;
            this.value = value;
            this.was = was;
            this.error = error;
        }
    }

    /** Shows the run in this editor, or clears what was shown when run is null. Call on the event thread. */
    static void apply(Editor editor, LupaCapture run) {
        String wanted = run == null ? "" : run.key();
        if (wanted.equals(editor.getUserData(SHOWN_FOR) == null ? "" : editor.getUserData(SHOWN_FOR))) {
            return;
        }
        List<Inlay<?>> oldInlays = editor.getUserData(SHOWN);
        if (oldInlays != null) {
            for (Inlay<?> inlay : oldInlays) {
                Disposer.dispose(inlay);
            }
        }
        List<RangeHighlighter> oldLines = editor.getUserData(LINES);
        if (oldLines != null) {
            for (RangeHighlighter line : oldLines) {
                editor.getMarkupModel().removeHighlighter(line);
            }
        }
        List<Inlay<?>> inlays = new ArrayList<>();
        List<RangeHighlighter> lines = new ArrayList<>();
        editor.putUserData(SHOWN, inlays);
        editor.putUserData(LINES, lines);
        editor.putUserData(SHOWN_FOR, wanted);
        if (run == null) {
            return;
        }
        Document document = editor.getDocument();
        Map<Integer, List<Piece>> pieces = pieces(run);
        List<LupaCapture.Change> focal = run.focal();
        int focalLine = !run.block || focal.isEmpty() ? -1 : focal.get(focal.size() - 1).line;
        int first = run.frames.get(0).line;
        int last = run.frames.get(run.frames.size() - 1).line;
        for (LupaCapture.Frame frame : run.frames) {
            int line = frame.line - 1;
            if (line < 0 || line >= document.getLineCount()) {
                continue;
            }
            boolean hot = frame.line == focalLine || (run.error != null && frame == run.frames.get(0));
            TextAttributes tint = new TextAttributes();
            tint.setBackgroundColor(hot ? HOT_BACK : RAN_BACK);
            RangeHighlighter mark = editor.getMarkupModel().addLineHighlighter(line, HighlighterLayer.ADDITIONAL_SYNTAX - 1, tint);
            Color dot = run.error != null && frame == run.frames.get(0) ? ERROR : hot ? VALUE : BRAND;
            boolean top = frame.line == first;
            boolean bottom = frame.line == last;
            boolean joined = run.block;
            // The path: a line down the gutter through every line that ran, with a dot on each.
            mark.setLineMarkerRenderer((shown, graphics, area) -> {
                Graphics2D g = (Graphics2D) graphics.create();
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int x = area.x + JBUI.scale(5);
                int middle = area.y + area.height / 2;
                if (joined) {
                    g.setColor(BRAND);
                    g.fillRect(x - 1, top ? middle : area.y, JBUI.scale(2), bottom ? middle - area.y : area.height - (top ? area.height / 2 : 0));
                }
                int size = JBUI.scale(hot ? 10 : 7);
                g.setColor(dot);
                g.fillOval(x - size / 2, middle - size / 2, size, size);
                g.dispose();
            });
            lines.add(mark);
            List<Piece> here = pieces.get(frame.line);
            if (here != null && !here.isEmpty()) {
                Inlay<?> inlay = editor.getInlayModel().addAfterLineEndElement(document.getLineEndOffset(line), false, new Pills(here));
                if (inlay != null) {
                    inlays.add(inlay);
                }
            }
        }
    }

    /** Line number to the pills to draw at its end. */
    private static Map<Integer, List<Piece>> pieces(LupaCapture run) {
        Map<Integer, List<Piece>> pieces = new LinkedHashMap<>();
        if (run.block) {
            for (LupaCapture.Change change : run.changes()) {
                pieces.computeIfAbsent(change.line, key -> new ArrayList<>()).add(new Piece(change.name, shorten(change.value), change.was == null ? null : shorten(change.was), false));
            }
            return pieces;
        }
        boolean first = true;
        for (LupaCapture.Frame frame : run.frames) {
            List<Piece> here = pieces.computeIfAbsent(frame.line, key -> new ArrayList<>());
            if (run.error != null && first) {
                here.add(new Piece("", run.error, null, true));
            }
            int shown = 0;
            for (String[] pair : LupaCapture.pairs(frame.values)) {
                if (!"this".equals(pair[0]) && shown++ < 4) {
                    here.add(new Piece(pair[0], shorten(pair[1]), null, run.error != null && first));
                }
            }
            first = false;
        }
        return pieces;
    }

    private static String shorten(String value) {
        return value.length() > 70 ? value.substring(0, 70) + "…" : value;
    }

    /** The pills after the end of one line. */
    private static final class Pills implements EditorCustomElementRenderer {

        private final List<Piece> pieces;

        Pills(List<Piece> pieces) {
            this.pieces = pieces;
        }

        private static Font font(Editor editor) {
            Font plain = editor.getColorsScheme().getFont(EditorFontType.PLAIN);
            return plain.deriveFont(plain.getSize2D() * 0.92f);
        }

        @Override
        public int calcWidthInPixels(@NotNull Inlay inlay) {
            Editor editor = inlay.getEditor();
            FontMetrics metrics = editor.getContentComponent().getFontMetrics(font(editor));
            int width = JBUI.scale(18);
            for (Piece piece : pieces) {
                width += metrics.stringWidth(label(piece) + piece.value) + JBUI.scale(16) + JBUI.scale(8);
                if (piece.was != null) {
                    width += metrics.stringWidth("was " + piece.was) + JBUI.scale(8);
                }
            }
            return width;
        }

        private static String label(Piece piece) {
            return piece.name.isEmpty() ? "" : piece.name + " = ";
        }

        @Override
        public void paint(@NotNull Inlay inlay, @NotNull Graphics graphics, @NotNull Rectangle region, @NotNull TextAttributes attributes) {
            Editor editor = inlay.getEditor();
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            Font font = font(editor);
            g.setFont(font);
            FontMetrics metrics = g.getFontMetrics(font);
            int x = region.x + JBUI.scale(18);
            int baseline = region.y + editor.getAscent();
            int pad = JBUI.scale(8);
            for (Piece piece : pieces) {
                String label = label(piece);
                int width = metrics.stringWidth(label + piece.value) + pad * 2;
                g.setColor(piece.error ? ERROR_PILL : PILL);
                g.fillRoundRect(x, region.y + JBUI.scale(2), width, region.height - JBUI.scale(4), JBUI.scale(8), JBUI.scale(8));
                g.setColor(editor.getColorsScheme().getDefaultForeground());
                g.drawString(label, x + pad, baseline);
                g.setColor(piece.error ? ERROR : VALUE);
                g.drawString(piece.value, x + pad + metrics.stringWidth(label), baseline);
                x += width + JBUI.scale(8);
                if (piece.was != null) {
                    g.setColor(WAS);
                    g.drawString("was " + piece.was, x, baseline);
                    x += metrics.stringWidth("was " + piece.was) + JBUI.scale(8);
                }
            }
            g.dispose();
        }
    }
}
