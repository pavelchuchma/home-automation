package org.chuma.homecontroller.extensions.external.inverter;

import junit.framework.TestCase;

import org.chuma.homecontroller.extensions.external.inverter.InverterManager.MinSocRewrite;

import static org.chuma.homecontroller.extensions.external.inverter.InverterManager.MAX_MIN_SOC_REWRITES;
import static org.chuma.homecontroller.extensions.external.inverter.InverterManager.getMinSocRewrite;

/**
 * Unit tests for {@link InverterManager#getMinSocRewrite}. No inverter hardware is involved.
 */
public class MinSocReassertTest extends TestCase {

    public void testDroppedWriteIsRewritten() {
        assertEquals(MinSocRewrite.WRITE, getMinSocRewrite(20, 100, 0));
        assertEquals(MinSocRewrite.WRITE, getMinSocRewrite(100, 20, 0));
    }

    public void testMatchingValueIsNotRewritten() {
        assertEquals(MinSocRewrite.NONE, getMinSocRewrite(20, 20, 0));
    }

    public void testNothingBeforeTheReserveApplied() {
        assertEquals(MinSocRewrite.NONE, getMinSocRewrite(-1, 100, 0));
    }

    public void testFailedReadIsNotOverwritten() {
        // an unread holding register decodes to 0
        assertEquals(MinSocRewrite.NONE, getMinSocRewrite(20, 0, 0));
        assertEquals(MinSocRewrite.NONE, getMinSocRewrite(20, 9, 0));
        assertEquals(MinSocRewrite.NONE, getMinSocRewrite(20, 255, 0));
    }

    public void testRangeLimitsAreRewritten() {
        assertEquals(MinSocRewrite.WRITE, getMinSocRewrite(20, 10, 0));
        assertEquals(MinSocRewrite.WRITE, getMinSocRewrite(20, 100, 0));
    }

    public void testRewritesAreBounded() {
        assertEquals(MinSocRewrite.WRITE, getMinSocRewrite(20, 100, MAX_MIN_SOC_REWRITES - 1));
        assertEquals(MinSocRewrite.GIVE_UP, getMinSocRewrite(20, 100, MAX_MIN_SOC_REWRITES));
        assertEquals(MinSocRewrite.NONE, getMinSocRewrite(20, 100, MAX_MIN_SOC_REWRITES + 1));
    }

    public void testMatchingValueAfterGivingUpIsQuiet() {
        assertEquals(MinSocRewrite.NONE, getMinSocRewrite(20, 20, MAX_MIN_SOC_REWRITES));
    }
}
