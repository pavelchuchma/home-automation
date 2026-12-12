/******************************************************************************/
/*Files to Include                                                            */
/******************************************************************************/

#if defined(__XC)
#include <xc.h>         /* XC8 General Include File */
#elif defined(HI_TECH_C)
#include <htc.h>        /* HiTech General Include File */
#elif defined(__18CXX)
#include <p18cxxx.h>    /* C18 General Include File */
#endif

#if defined(__XC) || defined(HI_TECH_C)

#include <stdint.h>         /* For uint8_t definition */
#include <stdbool.h>        /* For true/false definition */

#endif

#include "uart.h"
#include "system.h"
#include "user.h"

volatile RWBuffer receiveQueue;
volatile Packet receivedPacket;
volatile Packet outPacket;
volatile PacketBuffer sendPacketBuffer;

/**
 * Waits for isUartSendBufferFree() and puts packet to sendPacketBuffer
 * and starts transmission
 * @param source packet to be send
 * @return
 *  - 0 in case of success
 *  - 1 no data in source packet
 */
char uart_sendPacket(Packet *source) {
    while (!isUartSendBufferFree());
    if (!source->length) return 1;

    sendPacketBuffer.possition = 0;
    char crc = source->length;
    char eighthBits = 128;
    char i;

    for (i = 0; i < source->length; i++) {
        unsigned char c = source->bytes[i];
        crc += c;
        sendPacketBuffer.data[i] = (c & 127) + 128;
        if (c & 128) {
            eighthBits += (1 << i);
        }
    }
    crc += eighthBits;
    sendPacketBuffer.data[i++] = eighthBits;
    sendPacketBuffer.data[i++] = crc & 127;
    sendPacketBuffer.dataLength = i;
    PIE1bits.TXIE = 1;
    return 0;
}

/**
 * Puts char to receiveQueue
 * Increments appFlags.receiveBufferErrCount in case of full queue
 * @param c char to be put
 */
void uart_putReceiveQueue(char c) {
    char nextW = ((receiveQueue.w + 1) & 31);
    // check if full
    if (receiveQueue.r == nextW) {
        appFlags.uartReceiveBufferErrCount++;
        //reset buffer if it is full but no packet was received
        if (!receiveQueue.packetCount) {
            receiveQueue.r = 0;
            receiveQueue.w = 0;
        }
    } else {
        if (!(c & 128)) receiveQueue.packetCount++;
        receiveQueue.buff[receiveQueue.w] = c;
        receiveQueue.w = nextW;
    }
}

/**
 * Reads one packet from 'receiveQueue' to 'receivedPacket'
 * - If succeeded, then receivedPacket.length > 0
 * - receivedPacket.length == 0 if there are no data ready
 * - receivedPacket.length == 0 & appFlags.receiveCrcErrCount is incremented in case of error.
 */
void uart_readPacket() {
    receivedPacket.length = 0;
    if (!receiveQueue.packetCount) return;

    char dataLen = 0;
    char terminated = 0;
    char i, crcByte = 0, eighthBits = 0;
    for (i = 0; i < 9; i++) {
        // read char from buffer
        char c = receiveQueue.buff[receiveQueue.r];
        receiveQueue.r = (receiveQueue.r + 1) & 31;
        if (c & 128) {
            //data byte; the 8th one can only be the eighth-bits byte
            if (i < 7) receivedPacket.bytes[i] = c;
            eighthBits = c;
        } else {
            terminated = 1;
            crcByte = c;
            break;
        }
    }
    receivedPacket.length = 0;
    // every terminator in the queue is counted once
    if (terminated) receiveQueue.packetCount--;

    // a frame has 2 to 7 packet bytes, the eighth-bits byte and the terminator
    if (terminated && i >= 3) {
        dataLen = i - 1;

        char crc = dataLen + eighthBits;
        // compute CRC & set 8th bits

        if (!(eighthBits & 1)) receivedPacket.bytes[0] &= 127;
        crc += receivedPacket.bytes[0];
        if (dataLen == 1) goto eighthBitsDone;

        if (!(eighthBits & 2)) receivedPacket.bytes[1] &= 127;
        crc += receivedPacket.bytes[1];
        if (dataLen == 2) goto eighthBitsDone;

        if (!(eighthBits & 4)) receivedPacket.bytes[2] &= 127;
        crc += receivedPacket.bytes[2];
        if (dataLen == 3) goto eighthBitsDone;

        if (!(eighthBits & 8)) receivedPacket.bytes[3] &= 127;
        crc += receivedPacket.bytes[3];
        if (dataLen == 4) goto eighthBitsDone;

        if (!(eighthBits & 16)) receivedPacket.bytes[4] &= 127;
        crc += receivedPacket.bytes[4];
        if (dataLen == 5) goto eighthBitsDone;

        if (!(eighthBits & 32)) receivedPacket.bytes[5] &= 127;
        crc += receivedPacket.bytes[5];
        if (dataLen == 6) goto eighthBitsDone;

        if (!(eighthBits & 64)) receivedPacket.bytes[6] &= 127;
        crc += receivedPacket.bytes[6];

eighthBitsDone:
        // check CRC
        if ((crc & 127) == crcByte) {
            receivedPacket.length = dataLen;
            receivedPacket.isUart = 1;
            return;
        } else {
            //CRC failure, report CRC error
            appFlags.uartReceiveCrcErrCount++;
        }
    } else {
        //too short or too long packet, report CRC error
        appFlags.uartReceiveCrcErrCount++;
    }
}

/**
 * Returns pointer to RXCON register.
 * Access tp all registers by indirect mapping of RXB0CON using EWIN does not work!!!
 * But it is usable for other buffers registers.
 *
 * @param buffIndex
 * @return
 */
static unsigned char* can_getBufferConReg(unsigned char buffIndex) {
    switch (buffIndex) {
        case 0:
            return (unsigned char*)&RXB0CON; // return pointer to correct buffer
        case 1:
            return (unsigned char*)&RXB1CON;
        case 2:
            return (unsigned char*)&B0CON;
        case 3:
            return (unsigned char*)&B1CON;
        case 4:
            return (unsigned char*)&B2CON;
        case 5:
            return (unsigned char*)&B3CON;
        case 6:
            return (unsigned char*)&B4CON;
        default: //case 7:
            return (unsigned char*)&B5CON;
    }
}

void can_readPacket() {
    if (!COMSTATbits.NOT_FIFOEMPTY) {
        receivedPacket.length = 0;
        return;
    }
    // set EWIN4-0 to 00010ccc, where 'ccc' are 3 lowest bits of (CANCON.FP3-0)
    ECANCONbits.EWIN = 0b00010000 | CANCON;
    unsigned char *rxCon = can_getBufferConReg(CANCON & 0b00000111);

    if ((RXB0DLC & 0b00001111) > 6) {
        canReceiveLongMsgCount++;
    } else if (!(*rxCon & 0b10000000)) {
        // no RXFUL in selected buffer
        canReceiveMismatch++;
    } else {
        receivedPacket.nodeId = RXB0SIDH;
        receivedPacket.messageType = RXB0D0;
        receivedPacket.data[0] = RXB0D1;
        receivedPacket.data[1] = RXB0D2;
        receivedPacket.data[2] = RXB0D3;
        receivedPacket.data[3] = RXB0D4;
        receivedPacket.data[4] = RXB0D5;

        receivedPacket.length = (RXB0DLC & 0b00000111) + 1;
        receivedPacket.isUart = 0;
    }
    // clear RXFUL flag
    *rxCon &= 0b01111111;
}

// passes of the wait loop per MHz of the CPU clock; a pass takes 15 instruction cycles
#define CAN_SEND_TIMEOUT_LOOPS 1700u // about 100 ms
#define CAN_ABORT_LOOPS 85u // about 5 ms, longer than one frame
#define CAN_SEND_TIMEOUTS_TO_REINIT 3

static void can_selectTransmitBuffer(void) {
    //Select transmit buffer 0
    ECANCON = (ECANCON & 0b11100000) | 0b00000011;
}

/**
 * Waits until the previous frame is sent. Returns 0 if it was not sent in time.
 */
static char can_waitForTransmitBuffer(unsigned short loopsPerMHz) {
    // counted per MHz: the product does not fit 16 bits at 64 MHz
    for (char mhz = getCpuFrequency(); mhz; mhz--) {
        for (unsigned short loopsLeft = loopsPerMHz; loopsLeft; loopsLeft--) {
            if (!MAPPED_CONbits.MAPPED_TXREQ) return 1;
        }
    }
    return 0;
}

char can_sendPacket(Packet *source) {
    static char timeoutsInRow = 0;
    if (!source->length) return 1;

    can_selectTransmitBuffer();

    if (can_waitForTransmitBuffer(CAN_SEND_TIMEOUT_LOOPS)) {
        timeoutsInRow = 0;
    } else {
        // nobody acknowledges the previous frame: drop it, do not stop the main loop
        canSendTimeoutCount++;
        MAPPED_CONbits.MAPPED_TXREQ = 0;
        if (++timeoutsInRow >= CAN_SEND_TIMEOUTS_TO_REINIT || !can_waitForTransmitBuffer(CAN_ABORT_LOOPS)) {
            // the module does not give the buffer back: start it again
            timeoutsInRow = 0;
            setupCanBus(canBaudRatePrescaler);
            can_selectTransmitBuffer();
            MAPPED_CONbits.MAPPED_TXREQ = 0;
        }
    }

    RXB0SIDH = source->nodeId;
    RXB0SIDL = 0;
    RXB0D0 = source->messageType;
    RXB0D1 = source->data[0];
    RXB0D2 = source->data[1];
    RXB0D3 = source->data[2];
    RXB0D4 = source->data[3];
    RXB0D5 = source->data[4];
    RXB0DLC = source->length - 1;

    MAPPED_CONbits.MAPPED_TXREQ = 1; // send message
    return 0;
}
