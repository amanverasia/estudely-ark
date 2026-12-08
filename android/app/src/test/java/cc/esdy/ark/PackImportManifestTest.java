package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

import org.junit.Test;

/** Strict parsing and path validation of the signed MANIFEST.tsv (see docs/IMPORT-FROM-STORAGE.md §4). */
public class PackImportManifestTest {
    private static final String HASH = "0123456789abcdef".repeat(4);

    private static byte[] text(String... lines) {
        return String.join("\n", lines).getBytes(StandardCharsets.UTF_8);
    }

    private static void rejects(String... lines) {
        assertThrows(IOException.class, () -> PackImport.parse(text(lines), "sig"));
    }

    @Test public void validManifestWithCommentsBlankLinesCrlfAndBomParses() throws Exception {
        String manifest = "\uFEFF# Estudely Ark v1.0\r\n"
                + "\r\n"
                + "Core/01-General-Knowledge/a.zim\t123\t" + HASH + "\r\n"
                + "# another comment\n"
                + "Extras/iFixit/b.pdf\t0\t" + HASH + "\n";

        PackImport.Manifest m = PackImport.parse(manifest.getBytes(StandardCharsets.UTF_8), "armored");

        assertEquals("armored", m.signature);
        assertEquals(2, m.entries.size());
        assertEquals(123L, m.entries.get("Core/01-General-Knowledge/a.zim").bytes);
        assertEquals(HASH, m.entries.get("Core/01-General-Knowledge/a.zim").sha256);
        assertEquals(0L, m.entries.get("Extras/iFixit/b.pdf").bytes);
    }

    @Test public void wrongFieldCountIsRejected() {
        rejects("Core/01-General-Knowledge/a.zim\t12");
        rejects("Core/01-General-Knowledge/a.zim\t12\t" + HASH + "\textra");
    }

    @Test public void nonNumericSizeIsRejected() {
        rejects("Core/01-General-Knowledge/a.zim\t12x\t" + HASH);
    }

    @Test public void negativeSizeIsRejected() {
        rejects("Core/01-General-Knowledge/a.zim\t-1\t" + HASH);
    }

    @Test public void badHexIsRejected() {
        rejects("Core/01-General-Knowledge/a.zim\t1\t" + HASH.substring(1)); // 63 characters
        rejects("Core/01-General-Knowledge/a.zim\t1\t" + HASH.replace('0', 'g')); // not hex
    }

    @Test public void uppercaseHexIsRejected() {
        rejects("Core/01-General-Knowledge/a.zim\t1\t" + HASH.toUpperCase(Locale.ROOT));
    }

    @Test public void duplicatePathIsRejected() {
        rejects("a/b\t1\t" + HASH, "a/b\t2\t" + HASH);
    }

    @Test public void caseOnlyDuplicateIsRejected() {
        rejects("a/b\t1\t" + HASH, "A/b\t1\t" + HASH);
    }

    @Test public void emptyPathIsRejected() {
        rejects("\t1\t" + HASH);
    }

    @Test public void absolutePathIsRejected() {
        rejects("/a/b\t1\t" + HASH);
    }

    @Test public void backslashIsRejected() {
        rejects("a\\b\t1\t" + HASH);
    }

    @Test public void parentSegmentIsRejected() {
        rejects("../x\t1\t" + HASH);
        rejects("a/../../x\t1\t" + HASH);
    }

    @Test public void emptySegmentIsRejected() {
        rejects("a//b\t1\t" + HASH);
    }

    @Test public void controlCharacterIsRejected() {
        rejects("a/\u0001b\t1\t" + HASH);
    }

    @Test public void driveLetterInFirstSegmentIsRejected() {
        rejects("C:/x\t1\t" + HASH);
    }

    @Test public void moreThanMaxEntriesIsRejected() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i <= PackImport.MAX_ENTRIES; i++) {
            sb.append("Core/01-General-Knowledge/f").append(i).append(".zim\t1\t").append(HASH).append('\n');
        }
        assertThrows(IOException.class, () -> PackImport.parse(sb.toString().getBytes(StandardCharsets.UTF_8), "sig"));
    }

    @Test public void invalidUtf8IsRejected() {
        byte[] bytes = {'a', '/', 'b', '\t', '1', '\t', (byte) 0xff};
        assertThrows(IOException.class, () -> PackImport.parse(bytes, "sig"));
    }

    @Test public void emptyManifestIsRejected() {
        assertThrows(IOException.class, () -> PackImport.parse(new byte[0], "sig"));
    }
}
