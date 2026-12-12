package org.chuma.homecontroller.base.node;

/**
 * Generation of the firmware in the bridge (node 1). It belongs to the hardware of the installation.
 */
public enum BridgeFirmware {
    /**
     * Bridge at 1 MHz.
     */
    LEGACY(19200),
    /**
     * Bridge at 16 MHz.
     */
    FAST(125000);

    private final int baudRate;

    BridgeFirmware(int baudRate) {
        this.baudRate = baudRate;
    }

    /**
     * Baud rate of the serial line to the bridge.
     */
    public int getBaudRate() {
        return baudRate;
    }
}
