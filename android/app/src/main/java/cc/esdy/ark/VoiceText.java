package cc.esdy.ark;

/**
 * One short, visible passage at a time, regardless of the engine's (usually much larger)
 * input limit. Keep just the source and a cursor, even for a book-length web page.
 */
final class VoiceText {
    static final int MAX_PASSAGE = 180;
    private final String source;
    private int cursor, sequence, spokenFrom;
    private String active;
    private String passage;
    private int wordStart, wordEnd;

    VoiceText(String source) {
        this.source = source;
        advance();
    }

    String passage() { return passage; }
    int wordStart() { return wordStart; }
    int wordEnd() { return wordEnd; }

    /** An engine may deliver onDone/onStop long after a pause, speed change or restart. */
    String begin() {
        spokenFrom = wordStart;
        active = Integer.toString(++sequence);
        return active;
    }

    String remaining() { return passage.substring(spokenFrom); }
    boolean playing() { return active != null; }
    boolean accepts(String id) { return active != null && active.equals(id); }
    void pause() { active = null; }

    /** Ranges are UTF-16 offsets relative to the submitted suffix, not the whole passage. */
    boolean range(String id, int start, int end) {
        if (!accepts(id) || start < 0 || start >= end || end > passage.length() - spokenFrom
                || spokenFrom + start < wordStart || Character.isLowSurrogate(passage.charAt(spokenFrom + start))
                || Character.isHighSurrogate(passage.charAt(spokenFrom + end - 1))) return false;
        wordStart = spokenFrom + start;
        wordEnd = spokenFrom + end;
        return true;
    }

    boolean completed(String id) {
        if (!accepts(id)) return false;
        pause();
        advance();
        return true;
    }

    private void advance() {
        wordStart = wordEnd = 0;
        int length = source.length();
        while (cursor < length && space(source.charAt(cursor))) cursor++;
        if (cursor == length) {
            passage = null;
            return;
        }
        int end = cursor, lastSpace = -1;
        while (end < length && end - cursor < MAX_PASSAGE) {
            char c = source.charAt(end);
            if (c == '\n' || c == '\r') break;
            if (space(c)) lastSpace = end;
            end++;
            if (".!?।॥".indexOf(c) >= 0 && (end == length || space(source.charAt(end)))) break;
        }
        if (end < length && !space(source.charAt(end))) {
            if (lastSpace > cursor) end = lastSpace;
            else {
                // Even an unbroken URL must make progress. Avoid splitting a surrogate pair
                // or peeling a Hindi vowel sign off its consonant.
                int boundary = end;
                while (boundary > cursor && (continuation(source.charAt(boundary))
                        || source.charAt(boundary - 1) == '\u094d' || source.charAt(boundary - 1) == '\u200d')) boundary--;
                if (boundary > cursor) end = boundary;
                else if (Character.isLowSurrogate(source.charAt(end))) end--;
            }
        }
        passage = source.substring(cursor, end).trim();
        cursor = end;
    }

    private static boolean space(char c) {
        return c <= ' ' || Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\u200b';
    }

    private static boolean continuation(char c) {
        int type = Character.getType(c);
        return Character.isLowSurrogate(c) || type == Character.NON_SPACING_MARK
                || type == Character.COMBINING_SPACING_MARK || c == '\u200d';
    }
}
