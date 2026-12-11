package dev.lupa.idea;

/** Editor action: capture the variables at the caret's line, or at every selected line, in the running application. */
public final class WatchLineAction extends LupaActions {

    @Override
    boolean errors() {
        return false;
    }
}
