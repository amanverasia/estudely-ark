package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class StudyBackupTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final LocalDate day = LocalDate.of(2026, 12, 15);
    private final Bookmark pdf = Bookmark.of("Core/First aid.pdf", "", 12, "First aid", "");

    @Test public void distinctCardsAndExactArticlePlainPdfAndAttachedPdfSurviveRoundTrip() throws IOException {
        String archive = "Core/Wiki.zim";
        Bookmark article = Bookmark.of(archive, "A/पानी?print=1%20x&y=२", Bookmark.ARTICLE, "पानी", "Wiki");
        Bookmark attached = Bookmark.of(archive, "Documents/Report a.pdf", 4, "Report", "Wiki");
        Map<String, String> data = new HashMap<>();
        for (Bookmark source : List.of(pdf, pdf.atPage(13), article, attached, article)) {
            StudyCard card = StudyCard.create(source, "सवाल: <&>\t✍", "line 1\nline 2: 🪴")
                    .review(day, true).quiz(day, "line 1 line 2: 🪴");
            data.put(card.id, card.value());
            StudyCard saved = StudyDeck.read(data).cards.get(card.id);
            assertEquals(source.key(), saved.source.key());
            assertEquals(source.title, saved.source.title);
            assertEquals(source.archive, saved.source.archive);
            assertEquals(card.question, saved.question);
            assertEquals(card.answer, saved.answer);
            assertEquals(1, saved.correct);
            assertEquals(day.plusDays(1), saved.nextReview());
        }
        assertEquals(5, StudyDeck.read(data).cards.size());
    }

    @Test public void deletedSourceIsStillPracticableAndItsLocationIsPortable() throws IOException {
        Path root = temp.newFolder("old").toPath();
        Path file = Files.createDirectories(root.resolve("Core")).resolve("Guide.pdf");
        Files.createFile(file);
        Bookmark mark = Bookmark.of(Bookmark.relative(root.toFile(), file.toFile()), "", 7, "Guide", "");
        StudyCard card = StudyCard.create(mark, "Q", "A");
        Map<String, String> backup = Map.of(card.id, card.value());
        Files.delete(file);
        StudyCard restored = StudyDeck.read(StudyDeck.restore(Map.of(), backup, true)).cards.get(card.id);
        assertFalse(Files.exists(root.resolve(restored.source.path)));
        assertEquals(1, restored.quiz(day, "A").correct);
        Path newRoot = temp.newFolder("new").toPath();
        Path newFile = Files.createFile(Files.createDirectories(newRoot.resolve("Core")).resolve("Guide.pdf"));
        Bookmark relocated = Bookmark.of(Bookmark.relative(newRoot.toFile(), newFile.toFile()), "", 7, "Title changed", "");
        assertEquals(relocated.key(), restored.source.key());
    }

    @Test public void restoreMergeIsIdempotentAndLocalEditsAndGoalWin() throws IOException {
        StudyCard initial = StudyCard.create(pdf, "Q", "A").review(day, true);
        StudyCard edited = initial.edit("Updated", "Answer");
        StudyCard other = StudyCard.create(pdf, "Q2", "A2");
        assertEquals(initial.id, edited.id);
        assertEquals(initial.nextReview(), edited.nextReview());
        assertNotEquals(initial.id, other.id);
        Map<String, String> local = Map.of(edited.id, edited.value(), StudyDeck.GOAL, "5");
        Map<String, String> backup = Map.of(initial.id, initial.value(), other.id, other.value(), StudyDeck.GOAL, "9");
        Map<String, String> merged = StudyDeck.restore(local, backup, false);
        assertEquals(edited.value(), merged.get(edited.id));
        assertEquals(other.value(), merged.get(other.id));
        assertEquals(5, StudyDeck.read(merged).goal);
        assertEquals(merged, StudyDeck.restore(merged, backup, false));
        assertEquals(backup, StudyDeck.restore(local, backup, true));
        assertTrue(StudyDeck.restore(merged, Map.of(), true).isEmpty());
        assertEquals(2, local.size());
    }

    @Test public void malformedCardsAreRejectedEvenIfAValidLocalCopyWouldWin() throws IOException {
        StudyCard card = StudyCard.create(pdf, "Q", "A").review(day, true);
        String value = card.value();
        Map<String, String> local = Map.of(card.id, value);
        for (String path : List.of("/cache/source.pdf", "Core/../outside.pdf", "C:/outside.pdf")) {
            String unsafe = Base64.getEncoder().encodeToString(("12\t" + path + "\t").getBytes(StandardCharsets.UTF_8));
            String invalid = value.replace(pdf.key(), unsafe);
            assertThrows(IOException.class, () -> StudyDeck.restore(local, Map.of(card.id, invalid), false));
        }
        for (String invalid : List.of("", "2" + value.substring(1), value + ":extra",
                value.replace("2026-12-15", "2026-02-29"), value.replace(":1:0:0:", ":366:0:0:"),
                value.replace(":1:0:0:", ":1:0:1:"), value.replace(":UQ==:", ":/w==:"),
                StudyCard.create(pdf, " ", "answer").value(),
                StudyCard.create(pdf, "question", "a".repeat(StudyCard.MAX_TEXT + 1)).value())) {
            assertThrows(IOException.class, () -> StudyBackup.validate(Map.of(card.id, invalid)));
        }
        assertThrows(IOException.class, () -> StudyBackup.validate(Map.of("unknown", value)));
        assertThrows(IOException.class, () -> StudyBackup.validate(Map.of(StudyDeck.GOAL, "-1")));
        assertThrows(IOException.class, () -> StudyBackup.validate(Map.of(StudyDeck.GOAL, "501")));
        assertFalse(StudyCard.validText("\u2003\n\t"));
        assertFalse(StudyCard.validText("broken\ud800"));
        StudyBackup.validate(local);
    }

    @Test public void largeMergesFailAsAUnitAndProgressFitsAfterCreation() throws IOException {
        Map<String, String> first = new HashMap<>(), second = new HashMap<>();
        for (int i = 0; i < 300; i++) {
            StudyCard card = StudyCard.create(pdf, "Q", "क".repeat(StudyCard.MAX_TEXT));
            (i < 150 ? first : second).put(card.id, card.value());
        }
        StudyBackup.validate(first);
        StudyBackup.validate(second);
        assertThrows(IOException.class, () -> StudyDeck.restore(first, second, false));
        assertEquals(150, first.size());
        for (StudyCard card : StudyDeck.read(first).cards.values()) {
            for (int i = 0; i < 10; i++) card = card.review(day.plusDays(i), false);
            first.put(card.id, card.value());
        }
        StudyBackup.validate(first);
    }
}
