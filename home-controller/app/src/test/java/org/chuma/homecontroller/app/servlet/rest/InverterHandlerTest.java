package org.chuma.homecontroller.app.servlet.rest;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

import org.chuma.homecontroller.app.servlet.rest.impl.JsonWriter;
import org.chuma.homecontroller.extensions.external.inverter.ForceCharge;
import org.chuma.homecontroller.extensions.external.inverter.ForceChargePlanner;
import org.chuma.homecontroller.extensions.external.inverter.InverterManager;
import org.chuma.homecontroller.extensions.external.inverter.InverterState;
import org.chuma.homecontroller.extensions.external.inverter.impl.SolaxInverterModbusClient;

public class InverterHandlerTest {
    /**
     * Records the setter calls instead of writing them, nothing connects to the inverter.
     */
    private static class RecordingClient extends SolaxInverterModbusClient {
        final List<InverterState.PgridBias> pgridBias = new ArrayList<>();

        RecordingClient() throws Exception {
            super("127.0.0.1");
        }

        @Override
        public synchronized void setPgridBias(InverterState.PgridBias value) {
            pgridBias.add(value);
        }
    }

    private static Map<String, String[]> params(String... keyValues) {
        Map<String, String[]> map = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put(keyValues[i], new String[]{keyValues[i + 1]});
        }
        return map;
    }

    private static String batteryOwnerJson(String owner, InverterManager.BatteryRefusal refusal) {
        JsonWriter writer = new JsonWriter(false);
        try (JsonWriter root = writer.startObject()) {
            InverterHandler.writeBatteryOwner(root, owner, refusal);
        }
        return writer.toString();
    }

    private static String forceChargeJson(ForceCharge.Status status) {
        JsonWriter writer = new JsonWriter(false);
        try (JsonWriter root = writer.startObject()) {
            InverterHandler.writeForceCharge(root, status);
        }
        return writer.toString();
    }

    private static long millis(String time) {
        return LocalDateTime.parse(time).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    @Test
    public void forceChargeOnWithPlan() {
        LocalDateTime until = LocalDateTime.parse("2026-12-09T07:00");
        ForceChargePlanner.Plan plan = new ForceChargePlanner.Plan(List.of(
                new ForceChargePlanner.Slot(LocalDateTime.parse("2026-12-09T02:30"), 2.25, 1.2)), 1.2, 2.7, 100);
        String json = forceChargeJson(new ForceCharge.Status(null, until, 100, 88, until, false, null, true, plan));

        Assert.assertTrue(json, json.contains("\"forceCharge\":{"));
        Assert.assertTrue(json, json.contains("\"unavailable\":null"));
        Assert.assertTrue(json, json.contains("\"until\":" + millis("2026-12-09T07:00")));
        Assert.assertTrue(json, json.contains("\"charging\":true"));
        Assert.assertTrue(json, json.contains("\"from\":" + millis("2026-12-09T02:30")));
        Assert.assertTrue(json, json.contains("\"to\":" + millis("2026-12-09T02:45")));
    }

    @Test
    public void forceChargeOffAndBlocked() {
        String json = forceChargeJson(new ForceCharge.Status(null, null, 100, 35, null, false,
                "No electricity prices for now", false, null));

        Assert.assertTrue(json, json.contains("\"until\":0"));
        Assert.assertTrue(json, json.contains("\"deadline\":0"));
        Assert.assertTrue(json, json.contains("\"blocked\":\"No electricity prices for now\""));
        Assert.assertFalse(json, json.contains("\"slots\""));
    }

    @Test
    public void batteryOwnerWithoutRefusal() {
        String json = batteryOwnerJson("FORCE_DISCHARGE", null);

        Assert.assertTrue(json, json.contains("\"batteryOwner\":\"FORCE_DISCHARGE\""));
        // written as null, a missing attribute would keep the previous refusal in the UI
        Assert.assertTrue(json, json.contains("\"refusedOwner\":null"));
        Assert.assertTrue(json, json.contains("\"refusal\":null"));
    }

    @Test
    public void batteryOwnerRefused() {
        String json = batteryOwnerJson("NONE",
                new InverterManager.BatteryRefusal("FORCE_DISCHARGE", "the inverter is Idle"));

        Assert.assertTrue(json, json.contains("\"batteryOwner\":\"NONE\""));
        Assert.assertTrue(json, json.contains("\"refusedOwner\":\"FORCE_DISCHARGE\""));
        Assert.assertTrue(json, json.contains("\"refusal\":\"the inverter is Idle\""));
    }

    @Test
    public void pgridBiasOn() throws Exception {
        RecordingClient client = new RecordingClient();

        InverterHandler.applyAction(client, true, params("id", "inverter", "pgridBias", "true"));

        Assert.assertEquals(List.of(InverterState.PgridBias.Grid), client.pgridBias);
    }

    @Test
    public void pgridBiasOff() throws Exception {
        RecordingClient client = new RecordingClient();

        InverterHandler.applyAction(client, true, params("id", "inverter", "pgridBias", "false"));

        Assert.assertEquals(List.of(InverterState.PgridBias.Disable), client.pgridBias);
    }

    @Test
    public void pgridBiasOnRejectedWithoutExport() throws Exception {
        RecordingClient client = new RecordingClient();

        Assert.assertThrows(IllegalStateException.class,
                () -> InverterHandler.applyAction(client, false, params("id", "inverter", "pgridBias", "true")));

        Assert.assertTrue(client.pgridBias.isEmpty());
    }

    @Test
    public void pgridBiasOffWithoutExport() throws Exception {
        RecordingClient client = new RecordingClient();

        InverterHandler.applyAction(client, false, params("id", "inverter", "pgridBias", "false"));

        Assert.assertEquals(List.of(InverterState.PgridBias.Disable), client.pgridBias);
    }

    @Test
    public void nothingWrittenWithoutParam() throws Exception {
        RecordingClient client = new RecordingClient();

        InverterHandler.applyAction(client, true, params("id", "inverter"));

        Assert.assertTrue(client.pgridBias.isEmpty());
    }
}
