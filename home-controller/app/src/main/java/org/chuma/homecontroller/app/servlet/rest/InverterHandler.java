package org.chuma.homecontroller.app.servlet.rest;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;

import org.eclipse.jetty.server.Request;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.chuma.homecontroller.app.servlet.rest.impl.JsonWriter;
import org.chuma.homecontroller.extensions.external.inverter.ForceCharge;
import org.chuma.homecontroller.extensions.external.inverter.ForceChargePlanner;
import org.chuma.homecontroller.extensions.external.inverter.InverterManager;
import org.chuma.homecontroller.extensions.external.inverter.InverterState;
import org.chuma.homecontroller.extensions.external.inverter.impl.SolaxInverterModbusClient;
import org.chuma.homecontroller.extensions.external.inverter.impl.SolaxInverterMonitor;

/**
 * The inverter: {@code /rest/inverter/status} with the force charge plan, {@code /action} writes to the inverter
 * or switches the force charge. The action runs synchronously, so that a rejected change comes back as 400
 * with the message for the dialog.
 */
public class InverterHandler extends AbstractMonitorRestHandler<SolaxInverterMonitor> {
    private static final Logger log = LoggerFactory.getLogger(InverterHandler.class);
    private final InverterManager manager;

    /**
     * @param manager null when the inverter is not managed
     */
    public InverterHandler(SolaxInverterMonitor monitor, InverterManager manager) {
        super("inverter", monitor);
        this.manager = manager;
    }

    @Override
    public void handle(String target, Request request, HttpServletResponse response) throws IOException {
        if (!target.startsWith(actionPath)) {
            super.handle(target, request, response);
            return;
        }
        response.setHeader("Access-Control-Allow-Origin", "*");
        response.setHeader("Access-Control-Allow-Headers", "*");
        try {
            Map<String, String[]> params = request.getParameterMap();
            processAction(getItemById(getMandatoryStringParam(params, "id")), params);
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
        } catch (RuntimeException e) {
            log.warn("Inverter action '{}' failed: {}", request.getQueryString(), e.toString());
            response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            response.setContentType("text/plain;charset=utf-8");
            response.getWriter().print(e.getMessage() != null ? e.getMessage() : e.toString());
        }
        request.setHandled(true);
    }

    @Override
    void writeJsonItemValues(JsonWriter jw, SolaxInverterMonitor monitor, HttpServletRequest request) {
        final InverterState state = monitor.getState();
        if (state == null) {
            return;
        }

        int pv = state.getPv1Power();
        int acPower = state.getGridPower();
        int epsPower = state.getEpsPower();
        int batPower = state.getBatteryPower();
        int feedInPower = state.getFeedInPower();

        jw.addAttribute("mode", state.getMode().toString());
        jw.addAttribute("batMode", state.getBatteryMode().toString());
        jw.addAttribute("manualMode", state.getManualMode().toString());
        jw.addAttribute("vppMode", state.getVppMode());
        jw.addAttribute("exportAllowed", isExportAllowed());
        if (manager != null) {
            writeBatteryOwner(jw, manager.getBatteryOwner(), manager.getBatteryRefusal());
            writeForceCharge(jw, manager.getForceChargeStatus(state));
        }
        jw.addAttribute("pgridBias", state.getPgridBias().toString());
        jw.addAttribute("pvPwr", pv);
        jw.addAttribute("acPwr", acPower);
        jw.addAttribute("epsPwr", epsPower);
        jw.addAttribute("feedInPwr", feedInPower);

        int load = acPower + epsPower - feedInPower;
        jw.addAttribute("load", load);
        writePhases(jw, state);
        // just for debug
        int diff = pv - (batPower + acPower);
        jw.addAttribute("diff", diff);

        jw.addAttribute("batPwr", batPower);
        jw.addAttribute("batSoc", state.getBatterySoc());
        jw.addAttribute("yieldToday", state.getYieldToday());
        jw.addAttribute("pvYieldToday", state.getPvYieldToday());
        jw.addAttribute("consumedToday", state.getConsumedEnergyToday());
        jw.addAttribute("feedInToday", state.getFeedInEnergyToday());
    }

    /**
     * Optional parameters: pgridBias (see {@link #applyAction}) and forceCharge (on|off).
     */
    @Override
    void processAction(SolaxInverterMonitor monitor, Map<String, String[]> requestParameters) {
        applyAction(monitor.getClient(), isExportAllowed(), requestParameters);
        String forceCharge = getStringParam(requestParameters, "forceCharge");
        if (forceCharge != null) {
            if (manager == null) {
                throw new IllegalStateException("The inverter is not managed");
            }
            manager.setForceCharge("on".equals(forceCharge));
        }
        // show the result without waiting for the next periodic refresh
        monitor.getStateSync(true);
    }

    private boolean isExportAllowed() {
        return manager != null && manager.isExportAllowed();
    }

    /**
     * Optional pgridBias: true targets the feed-in to ~+40 W (Grid), false to ~0 W (Disable). Grid is an
     * export, so it is rejected where export is not allowed.
     */
    static void applyAction(SolaxInverterModbusClient client, boolean exportAllowed,
                            Map<String, String[]> requestParameters) {
        Boolean pgridBias = getBooleanParam(requestParameters, "pgridBias");
        if (pgridBias != null) {
            if (pgridBias && !exportAllowed) {
                throw new IllegalStateException("Pgrid bias Grid rejected, export is not allowed in this deployment");
            }
            client.setPgridBias(pgridBias ? InverterState.PgridBias.Grid : InverterState.PgridBias.Disable);
        }
    }

    /**
     * Who holds the battery through a VPP mode, and who wants it and cannot get it. The refusal attributes
     * are written as null too: the UI keeps the last value of an attribute that is missing.
     */
    static void writeBatteryOwner(JsonWriter jw, String owner, InverterManager.BatteryRefusal refusal) {
        jw.addAttribute("batteryOwner", owner);
        jw.addAttribute("refusedOwner", refusal != null ? refusal.owner() : null);
        jw.addAttribute("refusal", refusal != null ? refusal.reason() : null);
    }

    /**
     * The force charge as one object. Times are epoch millis, 0 when there is none; the reasons are null when
     * they do not apply. The plan is sent also while the switch is off: it is what switching on would charge.
     */
    static void writeForceCharge(JsonWriter jw, ForceCharge.Status s) {
        try (JsonWriter fc = jw.startObjectAttribute("forceCharge")) {
            fc.addAttribute("unavailable", s.unavailable());
            fc.addAttribute("until", millis(s.until()));
            fc.addAttribute("deadline", millis(s.deadline()));
            fc.addAttribute("endOfPrices", s.endOfPrices());
            fc.addAttribute("targetSoc", s.targetSoc());
            fc.addAttribute("blocked", s.blocked());
            fc.addAttribute("charging", s.charging());
            fc.addAttribute("nothingToCharge", s.isNothingToCharge());
            ForceChargePlanner.Plan plan = s.plan();
            if (plan != null) {
                fc.addAttribute("kwh", plan.kwh());
                fc.addAttribute("cost", plan.cost());
                fc.addAttribute("finalSoc", plan.finalSoc());
                try (JsonWriter slots = fc.startArrayAttribute("slots")) {
                    for (ForceChargePlanner.Slot slot : plan.slots()) {
                        try (JsonWriter o = slots.startObject()) {
                            o.addAttribute("from", millis(slot.from()));
                            o.addAttribute("to", millis(slot.to()));
                            o.addAttribute("kwh", slot.kwh());
                        }
                    }
                }
            }
        }
    }

    private static long millis(LocalDateTime time) {
        return time != null ? time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() : 0;
    }

    /**
     * House load, grid meter power and phase voltage per phase, load computed the same way as the total one.
     */
    private static void writePhases(JsonWriter jw, InverterState state) {
        int[] grid = {state.getGrid1Power(), state.getGrid2Power(), state.getGrid3Power()};
        int[] eps = {state.getEps1Power(), state.getEps2Power(), state.getEps3Power()};
        int[] feedIn = {state.getFeedIn1Power(), state.getFeedIn2Power(), state.getFeedIn3Power()};
        double[] voltage = {state.getGrid1Voltage(), state.getGrid2Voltage(), state.getGrid3Voltage()};
        for (int i = 0; i < 3; i++) {
            jw.addAttribute("load" + (i + 1), grid[i] + eps[i] - feedIn[i]);
            jw.addAttribute("feedIn" + (i + 1), feedIn[i]);
            jw.addAttribute("voltage" + (i + 1), voltage[i]);
        }
    }
}
