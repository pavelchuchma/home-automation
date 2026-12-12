package org.chuma.homecontroller.app.configurator;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

import org.chuma.homecontroller.base.node.BridgeFirmware;
import org.chuma.homecontroller.base.packet.PacketUartIOMock;
import org.chuma.homecontroller.controller.nodeinfo.NodeInfoRegistry;

public class BridgeFirmwareTest {
    private final NodeInfoRegistry nodeInfoRegistry = new NodeInfoRegistry(new PacketUartIOMock());

    @Test
    public void baudRates() {
        assertEquals(19200, BridgeFirmware.LEGACY.getBaudRate());
        assertEquals(125000, BridgeFirmware.FAST.getBaudRate());
    }

    // a wrong generation leaves the bridge silent, so each installation is listed here
    @Test
    public void generationOfEachInstallation() {
        assertEquals(BridgeFirmware.LEGACY, new PiConfigurator(nodeInfoRegistry, null).getBridgeFirmware());
        assertEquals(BridgeFirmware.LEGACY, new PiPeConfigurator(nodeInfoRegistry, null).getBridgeFirmware());
        assertEquals(BridgeFirmware.LEGACY, new MartinConfigurator(nodeInfoRegistry, null).getBridgeFirmware());
        assertEquals(BridgeFirmware.LEGACY, new OndraConfigurator(nodeInfoRegistry, null).getBridgeFirmware());
    }
}
