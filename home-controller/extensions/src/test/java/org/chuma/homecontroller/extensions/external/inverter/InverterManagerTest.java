package org.chuma.homecontroller.extensions.external.inverter;

import java.time.Clock;

import org.junit.Assert;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.chuma.homecontroller.base.utils.Options;
import org.chuma.homecontroller.controller.persistence.StateMap;
import org.chuma.homecontroller.extensions.external.inverter.impl.SolaxInverterModbusClient;
import org.chuma.homecontroller.extensions.external.inverter.impl.AbstractSolaxInverterTestBase;

public class InverterManagerTest extends AbstractSolaxInverterTestBase {
    static Logger log = LoggerFactory.getLogger(InverterManagerTest.class.getName());
    private final Options options = new Options("../cfg/app.properties", "default-app.properties");
    private final ElectricitySpotPriceMonitor priceMonitor = new ElectricitySpotPriceMonitor(976.2, 450.0, 21);
    private final StateMap stateMap = new MemoryStateMap();

    public void testDoPowerManagement() throws InterruptedException {
        final SolaxInverterModbusClient client = new SolaxInverterModbusClient(localIp);
        while (priceMonitor.getDayPrices() == null) {
            log.info("Waiting for prices...");
            Thread.sleep(500);
        }
        final InverterManager manager = new InverterManager(client, options, priceMonitor, 8500, 10000, 5900, 4800, 4000, 4, stateMap, Clock.systemDefaultZone());
        manager.doPowerManagement();
    }

    //https://www.zive.cz/clanky/12-webu-a-sluzeb-pro-meteorologicke-geeky/sc-3-a-169154/default.aspx
    public void testDate() throws InterruptedException {
        final SolaxInverterModbusClient client = new SolaxInverterModbusClient(localIp);

        String s = "6:55-8:25;17:55-19:05";
        final InverterManager manager = new InverterManager(client, options, priceMonitor, 0, 10000, 5900, 4800, 4000, 4, stateMap, Clock.systemDefaultZone());
        manager.setHighTariffRanges(s);

        Thread.sleep(1200000);
    }

    public void testSetSOC() {
        final SolaxInverterModbusClient client = new SolaxInverterModbusClient(localIp);
        int origMinSocValue = client.getState().getSelfUseMinimalSoc();

        InverterManager manager = new InverterManager(client, options, priceMonitor, 0, 10000, 5900, 4800, 4000, 4, stateMap, Clock.systemDefaultZone());
        final int minSoc = 40;
        final int reserve = 13;

        manager.setMinimalSoc(minSoc);
        manager.setBatteryReserve(reserve);

        try {
            manager.applyMinBatterySoc(true);
            Assert.assertEquals(minSoc, client.getState().getSelfUseMinimalSoc());

            manager.applyMinBatterySoc(false);
            Assert.assertEquals(minSoc + reserve, client.getState().getSelfUseMinimalSoc());
        } finally {
            client.setSelfUseMinimalSoc(origMinSocValue);
        }
    }
}