package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public class ReadingHistoryTest {
    @Test public void roundTripsEntriesNewestFirst() {
        List<ReadingHistory.Entry> before = Arrays.asList(
                new ReadingHistory.Entry(1700000000000L, "/packs/ark/wiki.zim", "Wikipedia", "A/One", "One"),
                new ReadingHistory.Entry(1600000000000L, "/packs/ark/c.zim", "C Docs", "types", "Types"));
        List<ReadingHistory.Entry> after = ReadingHistory.decode(ReadingHistory.encode(before));
        assertEquals(2, after.size());
        assertEquals("One", after.get(0).title);
        assertEquals("A/One", after.get(0).entryPath);
        assertEquals("/packs/ark/c.zim", after.get(1).archivePath);
        assertEquals(1600000000000L, after.get(1).updatedAt);
    }

    @Test public void emptyHistoryIsEmpty() {
        assertTrue(ReadingHistory.decode("").isEmpty());
        assertTrue(ReadingHistory.decode(null).isEmpty());
        assertEquals("", ReadingHistory.encode(java.util.Collections.emptyList()));
    }

    @Test public void malformedRowsAreSkippedWithoutLosingTheRest() {
        String good = ReadingHistory.encode(Arrays.asList(
                new ReadingHistory.Entry(1L, "/a.zim", "A", "x", "X")));
        String raw = "not-a-number\u001f/b.zim\u001fB\u001fy\u001fY" + '\u001e'
                + "1\u001fonly-three-fields" + '\u001e' + good;
        List<ReadingHistory.Entry> out = ReadingHistory.decode(raw);
        assertEquals(1, out.size());
        assertEquals("/a.zim", out.get(0).archivePath);
    }

    @Test public void controlCharactersInTitlesAreFlattened() {
        ReadingHistory.Entry e = new ReadingHistory.Entry(5L, "/a.zim", "A\u001eB", "x", "Line\nBreak\u001fField");
        ReadingHistory.Entry out = ReadingHistory.decode(ReadingHistory.encode(Arrays.asList(e))).get(0);
        assertEquals("A B", out.archiveTitle);
        assertEquals("Line Break Field", out.title);
    }
}
