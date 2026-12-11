package dev.lupa.idea;

/** Editor action: capture the variables when an error leaves the class under the caret. */
public final class WatchErrorsAction extends LupaActions {

    @Override
    boolean errors() {
        return true;
    }
}
