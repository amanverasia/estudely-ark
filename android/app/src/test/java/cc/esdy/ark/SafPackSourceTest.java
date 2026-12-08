package cc.esdy.ark;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Folder display names extracted from SAF document and tree IDs. */
public class SafPackSourceTest {
    @Test public void extractsLastPathSegmentForChildAndRootDocumentIds() {
        assertEquals("Estudely-Ark-v1.0-2026-11",
                SafPackSource.lastPathSegment("primary:Download/ArkDrive/Estudely-Ark-v1.0-2026-11"));
        assertEquals("Ark", SafPackSource.lastPathSegment("primary:Ark"));
        assertEquals("Ark", SafPackSource.lastPathSegment("primary:Ark/"));
        assertEquals("1234-5678:", SafPackSource.lastPathSegment("1234-5678:"));
        assertEquals("ArkDrive", SafPackSource.lastPathSegment("ArkDrive"));
    }
}
