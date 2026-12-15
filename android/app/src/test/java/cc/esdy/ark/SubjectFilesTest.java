package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class SubjectFilesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void findsAbandonedImportAndRemovesOnlyTheChosenSubjectsKnownFiles() throws IOException {
        Path root = temp.getRoot().toPath();
        String food = "Core/03-Food-and-Growing", saved = "Core/01-General-Knowledge";
        List<String> files = new ArrayList<>(List.of("MANIFEST.tsv", food + "/a", food + "/b",
                saved + "/c", "AI/Runner/program", "Extras/iFixit/d"));
        ModuleCatalog catalog = ModuleCatalog.build(files, List.of(1L, 2L, 2L, 2L, 1L, 2L));
        files.add(null);
        for (String path : List.of("MANIFEST.tsv", food + "/a", food + "/b.part", food + "/note",
                saved + "/c", "AI/Runner/program", "Extras/iFixit/d.part")) {
            Files.createDirectories(root.resolve(path).getParent());
            Files.write(root.resolve(path), new byte[]{1, 2});
        }
        assertEquals(Map.of(food, 4L, "Extras/iFixit", 2L),
                SubjectFiles.leftovers(root.toFile(), catalog, files, Set.of(saved)));
        SubjectFiles.remove(root.toFile(), files, catalog.find(food));
        assertFalse(Files.exists(root.resolve(food + "/a")));
        assertFalse(Files.exists(root.resolve(food + "/b.part")));
        for (String path : List.of("MANIFEST.tsv", food + "/note", saved + "/c", "AI/Runner/program", "Extras/iFixit/d.part"))
            assertTrue(Files.exists(root.resolve(path)));
    }
}
