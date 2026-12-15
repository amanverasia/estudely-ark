package cc.esdy.ark;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import org.junit.Test;

public class BoundedInputTest {
    @Test public void acceptsEmptyAndShortBodies() throws IOException {
        byte[] body = "shared.txt\t14\n".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(new byte[0], BoundedInput.read(new ByteArrayInputStream(new byte[0]), "/list", 32));
        assertArrayEquals(body, BoundedInput.read(new ByteArrayInputStream(body), "/list", 32));
    }

    @Test public void acceptsExactLimitAcrossMultipleReads() throws IOException {
        byte[] body = new byte[9000];
        Arrays.fill(body, (byte) 'a');
        assertArrayEquals(body, BoundedInput.read(new ByteArrayInputStream(body), "/list", body.length));
    }

    @Test public void rejectsOneByteOverTheLimit() {
        ByteArrayInputStream in = new ByteArrayInputStream(new byte[5]);
        IOException error = assertThrows(IOException.class, () -> BoundedInput.read(in, "/pair", 4));
        assertEquals("/pair is larger than expected (limit: 4 bytes)", error.getMessage());
    }

    @Test public void stopsAfterTheFirstExcessByte() {
        ByteArrayInputStream in = new ByteArrayInputStream(new byte[100]);
        assertThrows(IOException.class, () -> BoundedInput.read(in, "/list", 4));
        assertEquals(95, in.available());
    }
}
