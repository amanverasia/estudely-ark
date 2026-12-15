package cc.esdy.ark;

/** Decides what happens to a persisted drive grant when MainActivity starts. */
final class ImportTreeState {
    private ImportTreeState() {}

    /**
     * True when the saved grant is an orphan: no import owns it and the activity is not being restored
     * mid-pick with that same folder.
     */
    static boolean releaseOnStart(String savedTree, String restoredTree, boolean importRunning) {
        return savedTree != null && !importRunning && !savedTree.equals(restoredTree);
    }
}
