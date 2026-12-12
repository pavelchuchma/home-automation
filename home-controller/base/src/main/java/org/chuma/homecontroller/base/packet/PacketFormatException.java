package org.chuma.homecontroller.base.packet;

import java.io.IOException;

/**
 * Received bytes do not form a valid packet. The stream itself is fine and the next packet can be read.
 */
public class PacketFormatException extends IOException {
    public PacketFormatException(String message) {
        super(message);
    }
}
