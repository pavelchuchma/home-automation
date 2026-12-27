package org.chuma.homecontroller.app.servlet.rest;

import java.util.Map;

import org.junit.Assert;
import org.junit.Test;

import org.chuma.homecontroller.app.servlet.rest.impl.JsonWriter;
import org.chuma.homecontroller.controller.actor.VoidOnOffActor;
import org.chuma.homecontroller.extensions.external.garage.GarageManager;

public class GarageHandlerTest {
    private final GarageManager garage = new GarageManager(new VoidOnOffActor("garageTest"));
    private final GarageHandler handler = new GarageHandler(garage, "Garáž");

    private String statusJson() {
        JsonWriter writer = new JsonWriter(false);
        try (JsonWriter object = writer.startObject()) {
            handler.writeJsonItemValues(object, garage, null);
        }
        return writer.toString();
    }

    private void action(String action) {
        handler.processAction(garage, Map.of("action", new String[]{action}));
    }

    @Test
    public void statusOfAnUnknownDoor() {
        Assert.assertEquals("{\"name\":\"Garáž\",\"pos\":-1,\"act\":\"stopped\",\"state\":\"UNKNOWN\"}", statusJson());
    }

    @Test
    public void statusOfAClosedDoor() {
        garage.onClosedContactPressed();
        Assert.assertEquals("{\"name\":\"Garáž\",\"pos\":1,\"act\":\"stopped\",\"state\":\"CLOSED\"}", statusJson());
    }

    @Test
    public void upOpensAndBlindCloses() {
        garage.onClosedContactPressed();
        action("up");
        Assert.assertEquals(GarageManager.State.OPENING, garage.getState());
        Assert.assertTrue(statusJson().contains("\"act\":\"movingUp\""));

        garage.onOpenContactPressed();
        action("blind");
        Assert.assertEquals(GarageManager.State.CLOSING, garage.getState());
        Assert.assertTrue(statusJson().contains("\"act\":\"movingDown\""));
    }

    @Test
    public void rejectsOtherActions() {
        Assert.assertThrows(IllegalArgumentException.class, () -> action("outshine"));
    }
}
