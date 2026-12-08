package cc.esdy.ark;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class PackWebClientTest {
    @Test public void maxRangeCapIs32MiB() {
        assertEquals(32L * 1024 * 1024, PackWebClient.MAX_RANGE_BYTES);
    }

    @Test public void normalAndClampedRanges() {
        assertArrayEquals(new long[]{0L, 16383L}, PackWebClient.range("bytes=0-16383", 34_401_279L));
        assertArrayEquals(new long[]{0L, 99L}, PackWebClient.range("bytes=0-999", 100L));
    }

    @Test public void openEndedAndLargeRangesAreCapped() {
        long cap = PackWebClient.MAX_RANGE_BYTES;
        assertArrayEquals(new long[]{0L, cap - 1}, PackWebClient.range("bytes=0-", 2_600_000_000L));
        assertArrayEquals(new long[]{0L, cap - 1}, PackWebClient.range("bytes=0-", 34_401_279L));
        assertArrayEquals(new long[]{100L, 100L + cap - 1}, PackWebClient.range("bytes=100-500000000", 2_600_000_000L));
        assertArrayEquals(new long[]{cap, 34_401_278L}, PackWebClient.range("bytes=" + cap + "-", 34_401_279L));
    }

    @Test public void suffixRangesAreHandledAndCapped() {
        long cap = PackWebClient.MAX_RANGE_BYTES;
        assertArrayEquals(new long[]{8976L, 9999L}, PackWebClient.range("bytes=-1024", 10_000L));
        assertArrayEquals(new long[]{2_500_000_000L, 2_500_000_000L + cap - 1},
                PackWebClient.range("bytes=-100000000", 2_600_000_000L));
    }

    @Test public void unsatisfiableAndMalformedRangesReturnNull() {
        assertNull(PackWebClient.range("bytes=10000-", 10_000L));
        assertNull(PackWebClient.range("bytes=50-10", 10_000L));
        assertNull(PackWebClient.range("bytes=-0", 10_000L));
        assertNull(PackWebClient.range("bytes=0-", 0L));
        assertNull(PackWebClient.range("bytes=abc", 10_000L));
        assertNull(PackWebClient.range("bytes=-", 10_000L));
        assertNull(PackWebClient.range("bytes=--5", 10_000L));
        assertNull(PackWebClient.range("bytes=0-10, 20-30", 10_000L));
        assertNull(PackWebClient.range(null, 10_000L));
        assertNull(PackWebClient.range("items=0-1", 10_000L));
    }
}
