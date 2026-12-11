package dev.lupa.idea;

import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.event.EditorFactoryEvent;
import com.intellij.openapi.editor.event.EditorFactoryListener;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;

/** When a file is opened, starts keeping the watches fresh and marks the lines that are watched in it. */
public final class LupaEditorListener implements EditorFactoryListener {

    @Override
    public void editorCreated(@NotNull EditorFactoryEvent event) {
        Editor editor = event.getEditor();
        Project project = editor.getProject();
        if (project == null || project.isDisposed() || !LupaClient.configured()) {
            return;
        }
        LupaWatches watches = LupaWatches.of(project);
        watches.start();
        try {
            watches.paint(editor);
        } catch (RuntimeException notNow) {
            // the next refresh marks it
        }
    }
}
