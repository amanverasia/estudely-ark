package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Unit tests for PdfActivity bitmap render bounds and cache sizing. */
public class PdfRenderSizeTest {
    @Test public void noRenderBeforeTheViewportHasRoomForAPage() {
        assertEquals(0, PdfActivity.pageWidth(0, 1f, 24));
        assertEquals(0, PdfActivity.pageWidth(25, 1f, 24));
        assertEquals(1056, PdfActivity.pageWidth(1080, 1f, 24));
        assertEquals(1596, PdfActivity.pageWidth(1080, 1.5f, 24));
    }

    @Test public void delayedCompletionCannotReplaceARecycledResizedOrReboundRow() {
        PdfActivity.RenderKey small = new PdfActivity.RenderKey(3, 880);
        PdfActivity.RenderKey next = new PdfActivity.RenderKey(4, 880);
        PdfActivity.RenderKey zoom = new PdfActivity.RenderKey(3, 2200);
        PdfActivity.RenderKey larger = new PdfActivity.RenderKey(3, 2700);
        assertTrue(small.matches(small, 880));
        assertFalse(small.matches(next, 880));
        assertFalse(small.matches(small, 2200)); // zoom changed; adapter has not rebound yet
        assertFalse(small.matches(zoom, 2200));
        assertNotEquals(small.cacheKey(), zoom.cacheKey());
        assertNotEquals(small.cacheKey(), next.cacheKey());
        assertEquals(zoom.cacheKey(), larger.cacheKey()); // both reuse the capped bitmap
        assertFalse(zoom.matches(larger, 2700));
        assertFalse(small.matches(new PdfActivity.RenderKey(3, 880), 880)); // zoomed back
        assertTrue(larger.matches(larger, 2700));
    }

    @Test public void normalPagesKeepRequestedWidthUpToMax() {
        int[] phone = PdfActivity.renderSize(1080, 595, 842);
        assertNotNull(phone);
        assertEquals(1080, phone[0]);
        assertEquals(1528, phone[1]);

        int[] zoomed = PdfActivity.renderSize(2048, 595, 842);
        assertNotNull(zoomed);
        assertEquals(2048, zoomed[0]);
        assertEquals(2898, zoomed[1]);
        assertTrue((long) zoomed[0] * zoomed[1] <= PdfActivity.MAX_RENDER_PIXELS);

        int[] cappedWidth = PdfActivity.renderSize(3240, 595, 842);
        assertNotNull(cappedWidth);
        assertEquals(2048, cappedWidth[0]);
        assertEquals(2898, cappedWidth[1]);
    }

    @Test public void tallPagesStayWithinHeightAndPixelBudgetAndPreserveAspect() {
        int[] ratios = {5, 10, 50};
        for (int r : ratios) {
            int[] sz = PdfActivity.renderSize(2048, 100, 100 * r);
            assertNotNull(sz);
            assertTrue("rw=" + sz[0], sz[0] >= 1 && sz[0] <= PdfActivity.MAX_RENDER_WIDTH);
            assertTrue("rh=" + sz[1], sz[1] >= 1 && sz[1] <= PdfActivity.MAX_RENDER_HEIGHT);
            assertTrue("pixels=" + ((long) sz[0] * sz[1]), (long) sz[0] * sz[1] <= PdfActivity.MAX_RENDER_PIXELS);
            double gotAspect = (double) sz[1] / sz[0];
            double err = Math.abs(gotAspect - r) / r;
            assertTrue("aspect err=" + err + " for 1:" + r, err <= 0.02);
        }
    }

    @Test public void ultraWidePageClampsWidthAndKeepsAtLeastOnePixelHeight() {
        int[] sz = PdfActivity.renderSize(4000, 2000, 100);
        assertNotNull(sz);
        assertEquals(PdfActivity.MAX_RENDER_WIDTH, sz[0]);
        assertTrue(sz[1] >= 1);
        assertTrue((long) sz[0] * sz[1] <= PdfActivity.MAX_RENDER_PIXELS);
    }

    @Test public void degenerateInputsReturnNull() {
        assertNull(PdfActivity.renderSize(0, 100, 100));
        assertNull(PdfActivity.renderSize(-10, 100, 100));
        assertNull(PdfActivity.renderSize(1080, 0, 100));
        assertNull(PdfActivity.renderSize(1080, 100, 0));
        assertNull(PdfActivity.renderSize(1080, -1, 100));
    }

    @Test public void cacheBytesForHeapRespectsBounds() {
        assertEquals(8 * 1024 * 1024, PdfActivity.cacheBytesForHeap(64L * 1024 * 1024));
        assertEquals(32 * 1024 * 1024, PdfActivity.cacheBytesForHeap(256L * 1024 * 1024));
        assertEquals(48 * 1024 * 1024, PdfActivity.cacheBytesForHeap(512L * 1024 * 1024));
        assertEquals(48 * 1024 * 1024, PdfActivity.cacheBytesForHeap(1024L * 1024 * 1024));
        assertEquals(4 * 1024 * 1024, PdfActivity.cacheBytesForHeap(0));
    }

    @Test public void pageAspectUsesRealDimensionsAndFallsBackForDegeneratePages() {
        assertEquals(842f / 595f, PdfActivity.pageAspect(595, 842), 0.0001f);
        assertEquals(0.5f, PdfActivity.pageAspect(200, 100), 0.0001f);
        assertEquals(PdfActivity.DEFAULT_ASPECT, PdfActivity.pageAspect(0, 100), 0f);
        assertEquals(PdfActivity.DEFAULT_ASPECT, PdfActivity.pageAspect(100, 0), 0f);
        assertEquals(PdfActivity.DEFAULT_ASPECT, PdfActivity.pageAspect(-1, -1), 0f);
    }

    @Test public void aspectCacheClaimsEachPageOnceAndIgnoresOutOfRange() {
        PdfActivity.AspectCache cache = new PdfActivity.AspectCache(3);
        assertEquals(0f, cache.get(0), 0f);
        assertTrue(cache.claim(0));
        assertFalse(cache.claim(0)); // already requested: the UI thread must not queue a second fetch
        cache.put(0, 1.5f);
        assertEquals(1.5f, cache.get(0), 0f);
        assertFalse(cache.claim(0)); // already loaded
        assertTrue(cache.claim(1));
        assertFalse(cache.claim(1));
        assertFalse(cache.claim(-1));
        assertFalse(cache.claim(3));
        assertEquals(0f, cache.get(3), 0f);
        cache.put(3, 2f); // out of range is ignored, not an exception
        cache.put(-1, 2f);
        assertEquals(0f, cache.get(-1), 0f);
        assertFalse(new PdfActivity.AspectCache(0).claim(0));
    }
}
