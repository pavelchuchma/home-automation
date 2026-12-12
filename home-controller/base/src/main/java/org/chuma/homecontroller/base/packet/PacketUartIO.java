package org.chuma.homecontroller.base.packet;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import com.fazecast.jSerialComm.SerialPort;
import com.fazecast.jSerialComm.SerialPortTimeoutException;


public class PacketUartIO extends AbstractPacketUartIO {
    // must fit the termios VTIME (one byte in tenths of a second)
    private static final int READ_TIMEOUT_MS = 10_000;
    PacketSerializer packetSerializer;
    AbstractSerialPortConnection serialPortConnection;
    private volatile int baudRate;

    public PacketUartIO(String portName, int baudRate) {
        this.baudRate = baudRate;
        packetSerializer = new PacketSerializer();
        serialPortConnection = new AbstractSerialPortConnection(portName) {
            @Override
            protected void initializePort() throws IOException {
                if (serialPort.setComPortParameters(PacketUartIO.this.baudRate, 8, SerialPort.ONE_STOP_BIT, SerialPort.NO_PARITY)
                        && serialPort.setComPortTimeouts(SerialPort.TIMEOUT_READ_BLOCKING, READ_TIMEOUT_MS, 0)) {
                    log.debug("Serial port '[{}] {}' configured.", serialPort.getSystemPortPath(), serialPort.getDescriptivePortName());
                } else {
                    throw new IOException("Failed to set configure port " + serialPort.getDescriptivePortName());
                }
            }

            @Override
            protected void readImpl() throws IOException {
                readPacket(inputStream);
            }
        };
    }

    /**
     * Sets the baud rate used when the port is opened; call it before {@link #start()}.
     */
    public void setBaudRate(int baudRate) {
        this.baudRate = baudRate;
    }

    /**
     * Reads one packet and passes it to the listeners. A damaged packet is dropped and a quiet line is no error;
     * any other exception means a broken port.
     */
    void readPacket(InputStream inputStream) throws IOException {
        try {
            processPacket(packetSerializer.readPacket(inputStream));
        } catch (PacketFormatException e) {
            log.warn("Damaged packet dropped: {}", e.getMessage());
        } catch (SerialPortTimeoutException e) {
            log.trace("Nothing received within {} ms", READ_TIMEOUT_MS);
        }
    }

    @Override
    protected void sendImpl(Packet packet) throws IOException {
        OutputStream outputStream = serialPortConnection.outputStream;
        if (outputStream == null) {
            throw new IOException("Serial port " + serialPortConnection.portName + " is not open");
        }
        PacketSerializer.writePacket(packet, outputStream);
    }

    @Override
    public void start() throws IOException {
        serialPortConnection.start();
    }

    @Override
    public void close() {
        serialPortConnection.stop();
    }
}
