package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import cc.esdy.ark.ModuleActivity.Item;
import cc.esdy.ark.ModuleActivity.Shelf;

import org.junit.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

public class ModuleShelfTest {
    private static final String HEALTH = "Core/02-Health-and-Sanitation";

    @Test public void groupsByOriginalFolderAndSortsByDisplayTitleWithStableTies() {
        Item later = new Item(HEALTH + "/a.zim", "WikiMed", "2026-10");
        Item first = new Item(HEALTH + "/z.zim", "alpha", "2026-11");
        Item tied = new Item(HEALTH + "/b.pdf", "Alpha", "PDF");
        Item dash = new Item(HEALTH + "/Guides/First-Aid/a.pdf", "Help", "PDF");
        Item underscore = new Item(HEALTH + "/Guides/First_Aid/b.pdf", "Doctor", "PDF");
        Shelf shelf = new Shelf(HEALTH, "संदर्भ", List.of(underscore, later, first, dash, tied));

        assertEquals(3, shelf.pdfs);
        assertEquals(2, shelf.archives);
        assertEquals("संदर्भ", shelf.rows.get(0).title);
        assertEquals(List.of(first, tied, later), shelf.rows.subList(1, 4));
        // These folder names display alike, but must not merge or reorder their books.
        assertEquals("Guides/First Aid", shelf.rows.get(4).title);
        assertSame(dash, shelf.rows.get(5));
        assertEquals("Guides/First Aid", shelf.rows.get(6).title);
        assertSame(underscore, shelf.rows.get(7));
    }

    @Test public void healthHasOneHeadingPerFolderAndOneRowPerReadableBook() throws Exception {
        List<Item> books = new ArrayList<>();
        try (InputStream in = getClass().getResourceAsStream("/MANIFEST.tsv")) {
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                String path = line.split("\t")[0];
                if (path.startsWith(HEALTH + "/") && (path.endsWith(".zim") || path.endsWith(".pdf")))
                    books.add(new Item(path, BookCatalog.title(path), ""));
            }
        }
        Shelf shelf = new Shelf(HEALTH, "Reference", books);
        assertEquals(440, shelf.pdfs);
        assertEquals(4, shelf.archives);
        assertEquals(18, shelf.rows.stream().filter(row -> row.type == Item.HEADING).count());
        assertEquals(444, shelf.rows.stream().filter(row -> row.type != Item.HEADING).map(row -> row.id).distinct().count());
        assertTrue(new Shelf(HEALTH, "Reference", List.of()).rows.isEmpty());
    }
}
