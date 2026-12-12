package org.chuma.homecontroller.base.node;

public enum CpuFrequency {
    unknown(-1),
    oneMHz(1),
    twoMHz(2),
    eightMHz(8),
    sixteenMHz(16),
    /**
     * 16 MHz with the PLL. Only a node firmware that knows it may be asked for it: an older one
     * falls back to 1 MHz and leaves the CAN bus.
     */
    sixtyFourMHz(64);

    private final int index;

    private CpuFrequency(int index) {
        this.index = index;
    }

    public static CpuFrequency get(int cpuFrequency) {
        switch (cpuFrequency) {
            case 1:
                return oneMHz;
            case 2:
                return twoMHz;
            case 8:
                return eightMHz;
            case 16:
                return sixteenMHz;
            case 64:
                return sixtyFourMHz;
            default:
                throw new IllegalArgumentException("Unsupported frequency value");
        }
    }

    public int getValue() {
        return index;
    }
}