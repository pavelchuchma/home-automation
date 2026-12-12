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

#include "system.h"
#include "Constants.h"
#include "uart.h"

char nodeId = NODE_ID;

AppFlags appFlags;
volatile PortConfig portConfig = {
    {0, 0, 0, 0},
    {0, 0, 0, 0},
    {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}
};

volatile char heartBeatCounter;
volatile unsigned short heartBeatPeriod;
volatile __uint24 receivedPacketCount;
volatile __uint24 receivedPacketCountOld;

volatile char canReceiveLongMsgCount;
volatile char canReceiveMismatch;
volatile char canSendTimeoutCount;
char canBaudRatePrescaler;
char resetCause;

volatile char switchBridgeLedOffCounter;

volatile ManualPwmData manualPwmPortData[3];
volatile char checkInput;

/**
 * Returns CPU Frequency in MHz
 */
char getCpuFrequency(void) {
    if ((OSCCON & 0b01110000) == 0b01110000) return OSCTUNEbits.PLLEN ? 64 : 16;
    if ((OSCCON & 0b01110000) == 0b01100000) return 8;
    if ((OSCCON & 0b01110000) == 0b01010000) return 4;
    if ((OSCCON & 0b01110000) == 0b01000000) return 2;
    return 1;
}

/* Refer to the device datasheet for information about available
oscillator configurations. */
void configureOscillator(char freqMHz) {
    // setup heart beat period
    heartBeatPeriod = heartBeatPeriod / getCpuFrequency() * freqMHz;

    // Oscillator setup
    if (freqMHz == 64) {
        if (getCpuFrequency() != 64) {
            // 16 MHz, then the PLL, then the primary oscillator (SCS = 00): only that one goes through the PLL
            OSCCON = 0b01110010; //IDLEN IRCF2 IRCF1 IRCF0 OSTS IOFS SCS1 SCS0
            OSCTUNE = 0b01000000; //INTSRC PLLEN ? TUN4 TUN3 TUN2 TUN1 TUN0
            OSCCON = 0b01110000; //IDLEN IRCF2 IRCF1 IRCF0 OSTS IOFS SCS1 SCS0
            // the clock switches to the PLL when it has locked, 2 ms at most
            for (unsigned short i = 8000; i; i--) {
                CLRWDT();
            }
        }
    } else if (freqMHz == 16) {
        OSCCON = 0b01110010; //IDLEN IRCF2 IRCF1 IRCF0 OSTS IOFS SCS1 SCS0
    } else if (freqMHz == 8) {
        OSCCON = 0b01100010; //IDLEN IRCF2 IRCF1 IRCF0 OSTS IOFS SCS1 SCS0
    } else if (freqMHz == 4) {
        OSCCON = 0b01010010; //IDLEN IRCF2 IRCF1 IRCF0 OSTS IOFS SCS1 SCS0
    } else if (freqMHz == 2) {
        OSCCON = 0b01000010; //IDLEN IRCF2 IRCF1 IRCF0 OSTS IOFS SCS1 SCS0
    } else {
        //set 1 MHz
        OSCCON = 0b00110010; //IDLEN IRCF2 IRCF1 IRCF0 OSTS IOFS SCS1 SCS0
    }
    if (freqMHz != 64) {
        // PLL off, after the clock has left it
        OSCTUNE = 0b00000000; //INTSRC PLLEN ? TUN4 TUN3 TUN2 TUN1 TUN0
    }

    // wait until new clock source is stable
#if !defined (__DEBUG)
    while (!OSCCONbits.HFIOFS);
#endif

    if (freqMHz == 64) {
        // Timer2 steps the software PWM: 16 MHz / 4 / 83 = 48.2 kHz, 48 steps = 1004 Hz
        PR2 = 82;
        T2CON = 0b00000101; // ? T2OUTPS3 T2OUTPS2 T2OUTPS1 T2OUTPS0 TMR2ON T2CKPS1 T2CKPS0
        PIE1bits.TMR2IE = 1;
    } else {
        // the main loop steps the software PWM
        PIE1bits.TMR2IE = 0;
    }

    /* Typical actions in this function are to tweak the oscillator tuning
    register, select new clock sources, and to wait until new clock sources
    are stable before resuming execution of the main project. */
}

void processSetPort() {
    //set tris
    /*    PORTA-D 0xF80-3
     *    TRISA-D 0xF92-5
     */
#define setPortRequest (*(MsgSetPortRequest*) &receivedPacket)
    outPacket.nodeId = nodeId;
    outPacket.messageType = MSG_SetPortResponse;
    outPacket.data[0] = receivedPacket.messageType;
    outPacket.length = 4;
    FSR1H = 0x0F;
    if (receivedPacket.length > 4) {
        // event mask
        portConfig.eventMask[receivedPacket.messageType - MSG_SetPortA] = setPortRequest.eventMask;
        if (receivedPacket.length == 6) {
            // set tris register
            FSR1L = (char) &TRISA + (receivedPacket.messageType - MSG_SetPortA);
            INDF1 = setPortRequest.trisValue;
            //store tris value to outPacket, extend packet size
            outPacket.data[2] = INDF1;
            outPacket.length = 5;
        }
    }
    FSR1L = (char) &PORTA + (receivedPacket.messageType - MSG_SetPortA);
    INDF1 = (INDF1 & ~setPortRequest.valueMask) | (setPortRequest.value & setPortRequest.valueMask);

    //store value to outPacket
    outPacket.data[1] = INDF1;

    // set checkInput
    checkInput = !!(portConfig.eventMask[0] | portConfig.eventMask[1] | portConfig.eventMask[2] | portConfig.eventMask[3]);
}

void checkInputChange() {
    if (!(portConfig.eventMask[0] | portConfig.eventMask[1] | portConfig.eventMask[2] | portConfig.eventMask[3])) return;

    outPacket.nodeId = nodeId;
    outPacket.length = 4;

    volatile unsigned char *ports = &PORTA;

    for (char port = 3; port != 255; port--) {
        char portValue = ports[port];
        char changed = (portValue ^ portConfig.oldValues[port]) & portConfig.eventMask[port];
        char maskToSend = 0;
        char currentBitMask = 128;
        for (char b = 7; b != 255; b--) {
            // was current bit changed?
            char *currentEventCounter = ((char *) portConfig.eventCounters) + (port << 3) + b;
            if (*currentEventCounter) {
                // too early, ignore change, decrement only
                (*currentEventCounter)--;
            } else {
                if (changed & currentBitMask) {
                    // pin is changed for long time
                    maskToSend |= currentBitMask;
                    // set delay to ignore next immediate changes
                    *currentEventCounter = PIN_CHANGE_LOOP_COUNT;
                }
            }
            // move to next bit
            currentBitMask = currentBitMask >> 1;
        }
        if (maskToSend) {
            // set bit-mask of changed bits
            outPacket.data[0] = maskToSend;
            portConfig.oldValues[port] = (portConfig.oldValues[port] & (maskToSend ^ 0xFF)) | (portValue & maskToSend);
            // set new values of port (+ clear bits outside event mask)
            outPacket.data[1] = portConfig.oldValues[port] & portConfig.eventMask[port];
            outPacket.messageType = MSG_OnPortAPinChange + port;
            if (nodeId == NODE_ROUTER) {
                uart_sendPacket(&outPacket);
            } else {
                can_sendPacket(&outPacket);
            }
        }
    }
}
