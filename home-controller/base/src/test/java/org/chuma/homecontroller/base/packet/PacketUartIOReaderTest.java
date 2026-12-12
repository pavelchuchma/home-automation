package org.chuma.homecontroller.base.packet;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

import com.fazecast.jSerialComm.SerialPortTimeoutException;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

public class PacketUartIOReaderTest {
    private static final byte[] GOOD_PACKET = {(byte) 153, (byte) 161, (byte) 228, (byte) 128, 33};
    private static final byte[] BAD_CRC_PACKET = {(byte) 153, (byte) 161, (byte) 228, (byte) 128, 44};

    private final PacketUartIO packetUartIO = new PacketUartIO("none", 19200);
    private final BlockingQueue<Packet> received = new ArrayBlockingQueue<>(10);

    public PacketUartIOReaderTest() {
        packetUartIO.addReceivedPacketListener(new IPacketUartIO.PacketReceivedListener() {
            @Override
            public void packetReceived(Packet packet) {
                received.add(packet);
            }

            @Override
            public void notifyRegistered(IPacketUartIO packetUartIO) {
            }
        });
    }

    @Test
    public void damagedPacketIsDroppedAndNextOneIsRead() throws Exception {
        byte[] data = new byte[BAD_CRC_PACKET.length + GOOD_PACKET.length];
        System.arraycopy(BAD_CRC_PACKET, 0, data, 0, BAD_CRC_PACKET.length);
        System.arraycopy(GOOD_PACKET, 0, data, BAD_CRC_PACKET.length, GOOD_PACKET.length);
        InputStream stream = new ByteArrayInputStream(data);

        packetUartIO.readPacket(stream);
        assertNull(received.poll(200, TimeUnit.MILLISECONDS));

        packetUartIO.readPacket(stream);
        assertEquals(new Packet(25, 33, new int[]{100}), received.poll(5, TimeUnit.SECONDS));
    }

    @Test
    public void readTimeoutIsNoError() throws Exception {
        packetUartIO.readPacket(new InputStream() {
            @Override
            public int read() throws IOException {
                throw new SerialPortTimeoutException("The read operation timed out before any data was returned.");
            }
        });
        assertNull(received.poll(200, TimeUnit.MILLISECONDS));
    }

    @Test
    public void brokenStreamIsAnError() {
        assertThrows(IOException.class, () -> packetUartIO.readPacket(new ByteArrayInputStream(new byte[0])));
    }

    @Test
    public void sendWithoutOpenPortFails() {
        assertThrows(IOException.class, () -> packetUartIO.send(new Packet(25, 33, new int[]{100})));
    }
}
