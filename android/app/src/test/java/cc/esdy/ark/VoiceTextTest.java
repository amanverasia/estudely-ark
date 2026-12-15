package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Locale;

import org.junit.Test;

public class VoiceTextTest {
    @Test public void contentChoosesVoiceIndependentlyOfAppLanguage() {
        assertEquals("hi-IN", VoiceLanguage.detect(null, "12. पानी को उबालें।").toLanguageTag());
        assertEquals("hi", VoiceLanguage.detect("en", "Ark\nपढ़कर सुनाएँ।").getLanguage());
        assertEquals("en-IN", VoiceLanguage.detect(null, "Boil the water.").toLanguageTag());
        assertEquals("en-GB", VoiceLanguage.detect("EN_gb", "Use clean water.").toLanguageTag());
        assertEquals("hi", VoiceLanguage.detect("hin", "ABC 123").getLanguage());
        assertNull(VoiceLanguage.detect("fr", "De l’eau propre."));
        assertNull(VoiceLanguage.detect(null, "हाय Привет мир"));
        assertNull(VoiceLanguage.detect(null, "••••"));
    }

    @Test public void onlyInstalledOfflineVoicesInTheOriginalLanguageQualify() {
        Locale english = Locale.forLanguageTag("en-IN"), hindi = Locale.forLanguageTag("hi-IN");
        int local = VoiceLanguage.rank(english, Locale.US, false, false, 100);
        assertTrue(local >= 0);
        assertTrue(VoiceLanguage.rank(english, english, false, false, 100) > local);
        assertTrue(VoiceLanguage.rank(english, english, true, false, 500) < 0);
        assertTrue(VoiceLanguage.rank(english, english, false, true, 500) < 0);
        assertTrue(VoiceLanguage.rank(hindi, english, false, false, 500) < 0);
        assertTrue(VoiceLanguage.rank(hindi, null, false, false, 500) < 0);
    }

    @Test public void pausedAndReplacedUtterancesCannotAdvanceOrMoveTheNewCursor() {
        VoiceText text = new VoiceText("Read this sentence first. Then this one.");
        String initial = text.begin();
        assertTrue(text.range(initial, 5, 9));
        text.pause();
        assertFalse(text.playing());
        assertFalse(text.completed(initial));
        String resumed = text.begin();
        assertEquals("this sentence first.", text.remaining());
        assertFalse(text.range(initial, 10, 18));
        assertFalse(text.completed(initial));
        assertTrue(text.range(resumed, 5, 13));
        assertEquals("sentence", text.passage().substring(text.wordStart(), text.wordEnd()));
        assertFalse(text.range(resumed, 0, 4));
        text.pause();
        String faster = text.begin();
        assertEquals("sentence first.", text.remaining());
        assertFalse(text.completed(resumed));
        assertTrue(text.completed(faster));
        assertFalse(text.completed(faster));
        assertEquals("Then this one.", text.passage());
        assertTrue(text.completed(text.begin()));
        assertNull(text.passage());
    }

    @Test public void enginesWithoutRangesRepeatOnlyTheInterruptedPassage() {
        VoiceText text = new VoiceText("शीर्षक\r\nपहला वाक्य। अगला वाक्य॥\n");
        assertEquals("शीर्षक", text.passage());
        text.completed(text.begin());
        assertEquals("पहला वाक्य।", text.passage());
        text.begin();
        text.pause();
        text.begin();
        assertEquals("पहला वाक्य।", text.remaining());
        assertNull(new VoiceText("\r\n \u00a0\u200b").passage());
    }

    @Test public void longArticlesAndUnbrokenWordsRoundTripWithoutSplittingSurrogatesOrVowels() {
        String part = "a".repeat(VoiceText.MAX_PASSAGE - 1) + "💧" + "का".repeat(500);
        String source = (part + "\nA paragraph of ordinary words. ").repeat(750);
        VoiceText text = new VoiceText(source);
        StringBuilder rebuilt = new StringBuilder();
        while (text.passage() != null) {
            String id = text.begin();
            String chunk = text.remaining();
            assertTrue(chunk.length() > 0 && chunk.length() <= VoiceText.MAX_PASSAGE);
            assertFalse(Character.isLowSurrogate(chunk.charAt(0)));
            assertFalse(Character.isHighSurrogate(chunk.charAt(chunk.length() - 1)));
            assertFalse(chunk.startsWith("ा"));
            rebuilt.append(chunk);
            assertTrue(text.completed(id));
        }
        assertEquals(source.replace(" ", "").replace("\n", ""), rebuilt.toString().replace(" ", ""));
    }

    @Test public void malformedEngineWordOffsetsAreIgnored() {
        VoiceText text = new VoiceText("Water 💧 is clean.");
        String id = text.begin();
        assertFalse(text.range(id, -1, 0));
        assertFalse(text.range(id, 7, 8));
        assertFalse(text.range(id, 6, 7));
        assertFalse(text.range(id, 8, Integer.MAX_VALUE));
        assertTrue(text.range(id, 6, 8));
        text.pause();
        text.begin();
        assertEquals("💧 is clean.", text.remaining());
    }

    @Test public void aConjunctAtTheLimitStaysTogether() {
        String conjunct = "क्ष";
        VoiceText text = new VoiceText("x".repeat(VoiceText.MAX_PASSAGE - 2) + conjunct + "म");
        assertTrue(text.completed(text.begin()));
        assertEquals(conjunct + "म", text.passage());
    }
}
