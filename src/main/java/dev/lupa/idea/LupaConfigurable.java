package dev.lupa.idea;

import javax.swing.JComponent;
import javax.swing.JPanel;

import com.intellij.openapi.options.Configurable;
import com.intellij.ui.components.JBPasswordField;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.Nullable;

/** Settings | Tools | Lupa. */
public final class LupaConfigurable implements Configurable {

    private JBTextField server;
    private JBTextField name;
    private JBPasswordField password;
    private JBTextField app;
    private boolean passwordTouched;

    @Override
    public @Nls String getDisplayName() {
        return "Lupa";
    }

    @Override
    public @Nullable JComponent createComponent() {
        server = new JBTextField();
        server.getEmptyText().setText("https://lupa.example.com:7400");
        name = new JBTextField();
        name.getEmptyText().setText("leave empty when signing in with an access token");
        password = new JBPasswordField();
        password.getEmptyText().setText("unchanged");
        app = new JBTextField();
        app.getEmptyText().setText("the name the application was started with, e.g. orders");
        JPanel panel = FormBuilder.createFormBuilder()
                .addLabeledComponent("Server address:", server)
                .addLabeledComponent("Name:", name)
                .addLabeledComponent("Password or access token:", password)
                .addLabeledComponent("Application:", app)
                .addComponentFillVertically(new JPanel(), 0)
                .getPanel();
        return panel;
    }

    @Override
    public boolean isModified() {
        LupaSettings.Values values = LupaSettings.get().getState();
        return !server.getText().trim().equals(values.server) || !name.getText().trim().equals(values.name)
                || !app.getText().trim().equals(values.app) || password.getPassword().length > 0;
    }

    @Override
    public void apply() {
        LupaSettings settings = LupaSettings.get();
        LupaSettings.Values values = settings.getState();
        values.server = server.getText().trim();
        values.name = name.getText().trim();
        values.app = app.getText().trim();
        if (password.getPassword().length > 0) {
            settings.password(new String(password.getPassword()));
            password.setText("");
        }
        LupaClient.forgetSession();
    }

    @Override
    public void reset() {
        LupaSettings.Values values = LupaSettings.get().getState();
        server.setText(values.server);
        name.setText(values.name);
        app.setText(values.app);
        password.setText("");
    }
}
