package cc.esdy.ark;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.Test;

public class RoomArticleTest {
    private static final String ROOT = "/s/token/book/2/";

    private static Document article(String base) throws Exception {
        byte[] html = ("<base href='" + base + "'><a id=next href='next page?q=1#note'>Next</a>"
                + "<img src='pic.png'><style>p{background:url(cover.png)}</style>").getBytes(StandardCharsets.UTF_8);
        RoomArchive.Resource item = new RoomArchive.Resource("A/part one/topic", "text/html", html.length,
                new ByteArrayInputStream(html));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (RoomResponse response = RoomArticle.render(item, "/s/token/", 2, "Book", new RoomText(null, "en"))) {
            response.send(output, false, null);
        }
        String reply = output.toString("UTF-8");
        return Jsoup.parse(reply.substring(reply.indexOf("\r\n\r\n") + 4));
    }

    @Test public void dotBaseKeepsLinksImagesAndStylesInTheRedirectTargetsDirectory() throws Exception {
        Document page = article(".");
        String directory = ROOT + "A/part%20one/";
        assertTrue(page.select("base").isEmpty());
        assertEquals(directory + "next%20page?q=1#note", page.expectFirst("#next").attr("href"));
        assertEquals(directory + "pic.png", page.expectFirst("img").attr("src"));
        assertTrue(page.select("style").html().contains(directory + "cover.png"));
    }

    @Test public void parentAndNestedDotSegmentsStayInTheBookAndFileBasesRemainFiles() throws Exception {
        assertEquals(ROOT + "A/pic.png", article("..").expectFirst("img").attr("src"));
        assertEquals(ROOT + "A/assets/pic.png", article("../assets/.?v=2#top").expectFirst("img").attr("src"));
        assertEquals(ROOT + "pic.png", article("../../../../..").expectFirst("img").attr("src"));
        assertEquals(ROOT + "A/other/pic.png", article("../other/index").expectFirst("img").attr("src"));
        assertEquals(ROOT + "A/part%20one/pic.png", article("#note").expectFirst("img").attr("src"));
    }
}
