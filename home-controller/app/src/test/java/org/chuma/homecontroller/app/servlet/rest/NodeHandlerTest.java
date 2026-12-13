package org.chuma.homecontroller.app.servlet.rest;

import org.junit.Assert;
import org.junit.Test;

public class NodeHandlerTest {
    @Test
    public void acceptsPwmPeriodInRange() {
        Assert.assertEquals(82, NodeHandler.validatePwmPeriod(82));
        Assert.assertEquals(165, NodeHandler.validatePwmPeriod(165));
        Assert.assertEquals(255, NodeHandler.validatePwmPeriod(255));
    }

    @Test
    public void rejectsPwmPeriodAboveOneKiloHertz() {
        Assert.assertThrows(IllegalArgumentException.class, () -> NodeHandler.validatePwmPeriod(81));
    }

    @Test
    public void rejectsPwmPeriodAboveTheRegister() {
        Assert.assertThrows(IllegalArgumentException.class, () -> NodeHandler.validatePwmPeriod(256));
    }
}
