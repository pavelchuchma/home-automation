package org.chuma.homecontroller.app.servlet.pages;

import org.junit.Test;
import static org.junit.Assert.assertArrayEquals;

public class NodeInfoDetailPageTest {
    @Test
    public void parsesDecimalAndHexAddresses() {
        assertArrayEquals(new int[]{6, 0x16, 0xF71}, NodeInfoDetailPage.parseAddresses("6, 0x16,0xF71"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsAddressOutOfRange() {
        NodeInfoDetailPage.parseAddresses("0x1000");
    }

    @Test(expected = NumberFormatException.class)
    public void rejectsText() {
        NodeInfoDetailPage.parseAddresses("6,abc");
    }
}
