package org.chuma.homecontroller.app.servlet.rest;

import javax.servlet.http.HttpServletRequest;
import java.util.Map;

import org.chuma.homecontroller.app.servlet.rest.impl.JsonWriter;
import org.chuma.homecontroller.extensions.external.garage.GarageManager;

/**
 * The garage door in the shape of louvers: position 0 = open (up), 1 = closed (down), -1 = unknown. The actions
 * are those of the louvers tools; an action repeated during its movement stops the door.
 */
public class GarageHandler extends AbstractRestHandler<GarageManager> {
    public static final String ID = "garage";
    private final String label;

    public GarageHandler(GarageManager garageManager, String label) {
        super(ID, garageManager);
        this.label = label;
    }

    @Override
    void writeJsonItemValues(JsonWriter jw, GarageManager garage, HttpServletRequest request) {
        jw.addAttribute("name", label);
        GarageManager.Status status = garage.getStatus();
        jw.addAttribute("pos", status.position());
        jw.addAttribute("act", status.activity().toString());
        jw.addAttribute("state", status.state().toString());
    }

    @Override
    void processAction(GarageManager garage, Map<String, String[]> requestParameters) {
        String action = getMandatoryStringParam(requestParameters, "action");
        switch (action) {
            case "up" -> garage.open();
            case "blind" -> garage.close();
            default -> throw new IllegalArgumentException("Unknown action '" + action + "'");
        }
    }
}
