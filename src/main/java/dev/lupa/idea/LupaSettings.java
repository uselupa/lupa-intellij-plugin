package dev.lupa.idea;

import com.intellij.credentialStore.CredentialAttributes;
import com.intellij.credentialStore.CredentialAttributesKt;
import com.intellij.ide.passwordSafe.PasswordSafe;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import org.jetbrains.annotations.NotNull;

/** Where the Lupa server is and who signs in. The password is kept in the IDE's password store. */
@State(name = "LupaSettings", storages = @Storage("lupa.xml"))
public final class LupaSettings implements PersistentStateComponent<LupaSettings.Values> {

    public static final class Values {
        public String server = "";
        public String name = "";
        public String app = "";
    }

    private Values values = new Values();

    public static LupaSettings get() {
        return ApplicationManager.getApplication().getService(LupaSettings.class);
    }

    @Override
    public @NotNull Values getState() {
        return values;
    }

    @Override
    public void loadState(@NotNull Values state) {
        values = state;
    }

    private static CredentialAttributes attributes() {
        return new CredentialAttributes(CredentialAttributesKt.generateServiceName("Lupa", "server password"));
    }

    /** Reads the password store; call it off the event thread. */
    public String password() {
        String stored = PasswordSafe.getInstance().getPassword(attributes());
        return stored == null ? "" : stored;
    }

    public void password(String password) {
        PasswordSafe.getInstance().setPassword(attributes(), password == null || password.isEmpty() ? null : password);
    }
}
