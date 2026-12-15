package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import org.junit.Test;

public class SharingAddressTest {
    @Test public void acceptsDisplayedAddressesAndPastedUrls() {
        SharingAddress address = SharingAddress.parse(" 10.0.0.4:47123 ");
        assertEquals("10.0.0.4", address.host);
        assertEquals(47123, address.port);
        assertEquals("sender.local", SharingAddress.parse("http://sender.local:8080/").host);
        assertEquals(65535, SharingAddress.parse("https://sender.local:65535/index.html").port);
    }

    @Test public void invalidInputCanBeCorrectedBeforeLeavingTheDialog() {
        for (String input : new String[]{"", " ", "phone", ":8080", "phone:", "phone:zero",
                "phone:0", "phone:-1", "phone:65536", "phone:999999999999", "a b:123",
                "ftp://phone:123", "http://user@phone:123"}) {
            assertNull(input, SharingAddress.parse(input));
        }
    }
}
