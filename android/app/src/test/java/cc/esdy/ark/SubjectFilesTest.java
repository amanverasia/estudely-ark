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
        SubjectFiles.remove(root.toFile(), files, catalog.find(food), Set.of(saved));
        assertFalse(Files.exists(root.resolve(food + "/a")));
        assertFalse(Files.exists(root.resolve(food + "/b.part")));
        for (String path : List.of("MANIFEST.tsv", food + "/note", saved + "/c", "AI/Runner/program", "Extras/iFixit/d.part"))
            assertTrue(Files.exists(root.resolve(path)));
    }

    @Test public void cancellingSubjectUpgradeOrRemovingLeftoversPreservesIndependentBooks() throws IOException {
        Path root = temp.getRoot().toPath();
        String subject = "Core/07-Computing-and-Documentation";
        String saved = subject + "/python.zim", other = subject + "/git.zim";
        List<String> files = List.of(saved, other);
        ModuleCatalog catalog = ModuleCatalog.build(files, List.of(4L, 3L));
        Files.createDirectories(root.resolve(subject));
        Files.write(root.resolve(saved), new byte[4]);
        Files.write(root.resolve(other + ".part"), new byte[2]);
        assertEquals(Map.of(subject, 2L), SubjectFiles.leftovers(root.toFile(), catalog, files, Set.of(saved)));
        SubjectFiles.remove(root.toFile(), files, catalog.find(subject), Set.of(saved));
        assertFalse(Files.exists(root.resolve(other + ".part")));
        assertTrue(Files.exists(root.resolve(saved)));
        Files.write(root.resolve(other), new byte[3]);
        SubjectFiles.remove(root.toFile(), files, catalog.find(saved), Set.of(other));
        assertFalse(Files.exists(root.resolve(saved)));
        assertTrue(Files.exists(root.resolve(other)));
    }
}
