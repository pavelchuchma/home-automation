package org.chuma.homecontroller.extensions.external.utils;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.UnknownHostException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import com.ghgande.j2mod.modbus.ModbusIOException;
import com.ghgande.j2mod.modbus.procimg.SimpleInputRegister;
import com.ghgande.j2mod.modbus.procimg.SimpleProcessImage;
import com.ghgande.j2mod.modbus.slave.ModbusSlave;
import com.ghgande.j2mod.modbus.slave.ModbusSlaveFactory;
import junit.framework.TestCase;

/**
 * Talks only to a Modbus slave on the loopback interface, never to a real device.
 */
public class ModbusClientHostResolutionTest extends TestCase {
    private static final String HOST = "device.local";
    private static final int REGISTER_VALUE = 1234;

    private ModbusSlave slave;
    private int port;

    @Override
    protected void setUp() throws Exception {
        port = findFreePort();
        slave = ModbusSlaveFactory.createTCPSlave(InetAddress.getLoopbackAddress(), port, 2, false);
        SimpleProcessImage processImage = new SimpleProcessImage(1);
        processImage.addInputRegister(new SimpleInputRegister(REGISTER_VALUE));
        slave.addProcessImage(1, processImage);
        slave.open();
    }

    @Override
    protected void tearDown() {
        ModbusSlaveFactory.close(slave);
    }

    public void testHostUnresolvableAtStartIsResolvedLater() {
        AtomicBoolean resolvable = new AtomicBoolean(false);
        ModbusClient client = createClient(false, host -> {
            if (!resolvable.get()) {
                throw new UnknownHostException(host);
            }
            return InetAddress.getLoopbackAddress();
        });

        try {
            client.refreshData();
            fail("refresh must fail while the host cannot be resolved");
        } catch (RuntimeException e) {
            assertTrue("an unresolvable host is an IO error, got " + e.getCause(), e.getCause() instanceof ModbusIOException);
        }

        resolvable.set(true);
        client.refreshData();
        assertEquals(REGISTER_VALUE, client.input.getUnsignedInt(0));
    }

    public void testHostIsResolvedForEveryNewConnection() {
        AtomicInteger resolveCount = new AtomicInteger();
        ModbusClient client = createClient(true, host -> {
            resolveCount.incrementAndGet();
            return InetAddress.getLoopbackAddress();
        });

        client.refreshData();
        client.refreshData();
        assertEquals(2, resolveCount.get());
    }

    public void testOpenConnectionIsNotResolvedAgain() {
        AtomicInteger resolveCount = new AtomicInteger();
        ModbusClient client = createClient(false, host -> {
            resolveCount.incrementAndGet();
            return InetAddress.getLoopbackAddress();
        });

        client.refreshData();
        client.refreshData();
        assertEquals(1, resolveCount.get());
    }

    private ModbusClient createClient(boolean closeConnection, ModbusClient.HostResolver resolver) {
        return new ModbusClient(HOST, port, closeConnection, 2000, new int[][]{{0, 0}}, new int[][]{}, new int[][]{}, resolver);
    }

    private static int findFreePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }
}
