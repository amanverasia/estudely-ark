package cc.esdy.ark;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ImportTreeStateTest {
    private static final String TREE = "content://provider/tree/drive";

    @Test public void releasesAGrantNoImportOrRestoreOwns() {
        assertTrue(ImportTreeState.releaseOnStart(TREE, null, false));
        assertTrue(ImportTreeState.releaseOnStart(TREE, "content://provider/tree/other", false));
    }

    @Test public void keepsTheGrantWhileAnImportRunsOrAPickIsRestored() {
        assertFalse(ImportTreeState.releaseOnStart(TREE, null, true));
        assertFalse(ImportTreeState.releaseOnStart(TREE, TREE, false));
        assertFalse(ImportTreeState.releaseOnStart(null, null, false));
    }
}
