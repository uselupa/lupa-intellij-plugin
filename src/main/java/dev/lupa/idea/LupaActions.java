package dev.lupa.idea;

import java.io.IOException;

import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.SelectionModel;
import com.intellij.openapi.editor.ex.EditorGutterComponentEx;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.util.ClassUtil;
import com.intellij.psi.util.PsiTreeUtil;
import org.jetbrains.annotations.NotNull;

/** What the editor actions share: find the lines and their classes, send the requests, say what happened. */
abstract class LupaActions extends AnAction {

    private static final int MOST_LINES = 60;

    /** True for the action that watches errors of a class; false for the one that watches lines. */
    abstract boolean errors();

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent event) {
        event.getPresentation().setEnabledAndVisible(event.getData(CommonDataKeys.EDITOR) != null
                && event.getData(CommonDataKeys.PSI_FILE) instanceof PsiJavaFile);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent event) {
        Project project = event.getProject();
        Editor editor = event.getData(CommonDataKeys.EDITOR);
        PsiFile file = event.getData(CommonDataKeys.PSI_FILE);
        if (project == null || editor == null || file == null) {
            return;
        }
        if (!LupaClient.configured()) {
            ShowSettingsUtil.getInstance().showSettingsDialog(project, LupaConfigurable.class);
            return;
        }
        try {
            watch(event, project, editor, file);
        } catch (RuntimeException failure) {
            report(project, "Not started: " + failure, NotificationType.ERROR);
        }
    }

    private void watch(AnActionEvent event, Project project, Editor editor, PsiFile file) {
        Document document = editor.getDocument();
        // A right-click next to the line numbers names its own line; otherwise the selection or the caret decides.
        Integer gutterLine = event.getData(EditorGutterComponentEx.LOGICAL_LINE_AT_CURSOR);
        int first;
        int last;
        SelectionModel selection = editor.getSelectionModel();
        if (gutterLine != null && gutterLine >= 0 && gutterLine < document.getLineCount()) {
            first = gutterLine;
            last = gutterLine;
        } else if (selection.hasSelection()) {
            first = document.getLineNumber(selection.getSelectionStart());
            last = document.getLineNumber(selection.getSelectionEnd());
            if (last > first && selection.getSelectionEnd() == document.getLineStartOffset(last)) {
                last--;
            }
        } else {
            first = document.getLineNumber(editor.getCaretModel().getOffset());
            last = first;
        }
        if (errors()) {
            last = first;
        }
        // A selection of several lines becomes ONE block watch from its first to its last line with code.
        int from = -1;
        int to = -1;
        for (int line = first; line <= last; line++) {
            String code = document.getText(new TextRange(document.getLineStartOffset(line), document.getLineEndOffset(line))).trim();
            if (last == first || hasCode(code)) {
                from = from < 0 ? line : from;
                to = line;
            }
        }
        if (from < 0) {
            report(project, "The selection has no line of code.", NotificationType.WARNING);
            return;
        }
        boolean shortened = to - from > MOST_LINES;
        if (shortened) {
            to = from + MOST_LINES;
        }
        int start = document.getLineStartOffset(from);
        String text = document.getText(new TextRange(start, document.getLineEndOffset(from)));
        int at = Math.min(start + (text.length() - text.stripLeading().length()), Math.max(start, document.getLineEndOffset(from) - 1));
        boolean anyClass = errors();
        String[] found = ReadAction.compute(() -> {
            PsiClass owner = PsiTreeUtil.getParentOfType(file.findElementAt(at), PsiClass.class, false);
            if (owner == null && anyClass && file instanceof PsiJavaFile && ((PsiJavaFile) file).getClasses().length > 0) {
                owner = ((PsiJavaFile) file).getClasses()[0];
            }
            PsiMethod method = PsiTreeUtil.getParentOfType(file.findElementAt(at), PsiMethod.class, false);
            return new String[] {owner == null ? null : ClassUtil.getJVMClassName(owner),
                    method == null || method.isConstructor() ? "" : method.getName()};
        });
        String className = found[0];
        if (className == null) {
            report(project, "Put the caret on a line of code inside a class first.", NotificationType.WARNING);
            return;
        }
        String methodName = found[1];
        int firstLine = from + 1;
        int lastLine = to + 1;
        boolean errors = errors();
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            String name = LupaWatches.shortName(className);
            boolean started = false;
            try {
                LupaClient.watch(errors ? "exception" : "line", className, errors ? 0 : firstLine, errors ? 0 : lastLine, null);
                started = true;
                report(project, errors ? "Catching errors in " + name + "."
                        : lastLine > firstLine ? "Watching lines " + firstLine + "–" + lastLine + " of " + name + " as one block."
                                + (shortened ? " A block can be at most " + MOST_LINES + " lines, so it was cut there." : "")
                        : "Watching line " + firstLine + " of " + name + ".", NotificationType.INFORMATION);
            } catch (IOException | RuntimeException failure) {
                report(project, "Not started: " + (failure.getMessage() == null ? failure.toString() : failure.getMessage()), NotificationType.ERROR);
            }
            LupaWatches.of(project).refreshSoon();
            if (!errors && started) {
                // The usual reason a watch never captures anything: the file on screen is not the version that runs.
                String warning = LupaClient.otherVersion(className, methodName, firstLine);
                if (warning != null) {
                    report(project, warning, NotificationType.WARNING);
                    LupaWatches.of(project).refreshSoon();
                }
            }
            ApplicationManager.getApplication().invokeLater(() -> {
                if (project.isDisposed()) {
                    return;
                }
                ToolWindow window = ToolWindowManager.getInstance(project).getToolWindow("Lupa");
                if (window != null) {
                    window.show();
                }
            });
        });
    }

    /** Lines that are empty, a comment, a lone brace or an annotation have no code of their own. */
    private static boolean hasCode(String trimmed) {
        return !(trimmed.isEmpty() || trimmed.startsWith("//") || trimmed.startsWith("/*") || trimmed.startsWith("*")
                || trimmed.startsWith("@") || trimmed.equals("{") || trimmed.equals("}") || trimmed.equals("});")
                || trimmed.equals(");") || trimmed.startsWith("} else") || trimmed.startsWith("import ")
                || trimmed.startsWith("package "));
    }

    /** Says it in a balloon and keeps it in the Lupa window, where it stays readable. */
    private static void report(Project project, String text, NotificationType type) {
        LupaWatches.of(project).lastAction(text);
        say(project, text, type);
    }

    static void say(Project project, String text, NotificationType type) {
        NotificationGroupManager.getInstance().getNotificationGroup("Lupa").createNotification(text, type).notify(project);
    }
}
