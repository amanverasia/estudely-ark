package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.Test;

public class HighlightTest {
    @Test public void repeatedPassagesHaveSeparateOffsetsAndStaleTextIsNotRepainted() {
        String passage = "पानी\r\n💧";
        String text = "First: " + passage + " Next: " + passage;
        Highlight first = Highlight.of(text.indexOf(passage), passage);
        Highlight last = Highlight.of(text.lastIndexOf(passage), passage);
        List<Highlight> saved = Highlight.read(Set.of(last.encoded(), "missing", "0:!", first.encoded()));
        assertEquals(2, saved.size());
        assertEquals(first.start, saved.get(0).start);
        assertEquals(last.start, saved.get(1).start);
        assertTrue(saved.get(1).matches(text));
        assertFalse(saved.get(1).matches(text.substring(0, last.start)));
        assertFalse(saved.get(0).matches(" " + text));
    }

    @Test public void boundsAreInUtf16AndARejectedSelectionIsNeverSilentlyTruncated() {
        String max = "💧".repeat(Highlight.MAX_LENGTH / 2);
        assertEquals(max, Highlight.read(Set.of(Highlight.of(0, max).encoded())).get(0).text);
        assertNull(Highlight.of(0, max + "x"));
        assertNull(Highlight.of(0, "word\ud83d"));
        assertNull(Highlight.of(0, "\udca7word"));
        assertNull(Highlight.of(-1, "word"));
        assertNull(Highlight.of(Integer.MAX_VALUE, "word"));
        assertNull(Highlight.of(1, "\t\n"));
    }
}
