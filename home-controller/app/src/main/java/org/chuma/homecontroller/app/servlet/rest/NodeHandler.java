package org.chuma.homecontroller.app.servlet.rest;

import javax.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Arrays;
import java.util.Date;
import java.util.Map;

import org.chuma.homecontroller.app.servlet.rest.impl.JsonWriter;
import org.chuma.homecontroller.app.servlet.rest.impl.NodeTestRunner;
import org.chuma.homecontroller.app.servlet.rest.impl.NodeTestRunners;
import org.chuma.homecontroller.base.node.MessageType;
import org.chuma.homecontroller.base.node.Node;
import org.chuma.homecontroller.controller.nodeinfo.LogMessage;
import org.chuma.homecontroller.controller.nodeinfo.NodeInfo;
import org.chuma.homecontroller.controller.nodeinfo.NodeInfoRegistry;

public class NodeHandler extends AbstractRestHandler<NodeInfo> {
    // PR2 of the firmware: 1004 Hz, the upper end of what the LDD drivers take
    static final int MIN_PWM_PERIOD = 82;
    static final int MAX_PWM_PERIOD = 255;
    private final NodeTestRunners testRunners;

    public NodeHandler(NodeInfoRegistry nodeInfoRegistry) {
        super("nodes", "nodes", nodeInfoRegistry.getNodeInfos(),
                nodeInfo -> String.valueOf(nodeInfo.getNode().getNodeId()));

        this.testRunners = new NodeTestRunners();
        nodeInfoRegistry.registerAddNodeListener(
                info -> NodeHandler.this.addMapItem(
                        info, nodeInfo -> String.valueOf(nodeInfo.getNode().getNodeId())));
    }

    private static String dateAsString(Date date) {
        return (date != null) ? String.valueOf(date) : null;
    }

    @Override
    void writeJsonItemValues(JsonWriter jw, NodeInfo info, HttpServletRequest request) {
        final Map<String, String[]> parameterMap = request.getParameterMap();
        int maxAgeMs = getIntParam(parameterMap, "maxAgeMs", 5_000);

        final Node node = info.getNode();
        jw.addAttribute("name", node.getName());
        long lastPingAge = (info.getLastPingTime() != null) ? (new Date().getTime() - info.getLastPingTime().getTime()) / 1000 : -1;
        jw.addAttribute("lastPingAge", lastPingAge);
        jw.addAttribute("buildTime", dateAsString(info.getBuildTime()));
        jw.addAttribute("bootTime", dateAsString(info.getBootTime()));
        NodeTestRunner.Mode testMode = testRunners.getTestMode(info);
        if (testMode != null) {
            jw.addAttribute("testMode", testMode.toString());
        }

        try (JsonWriter arrayWriter = jw.startArrayAttribute("messages")) {
            for (LogMessage m : info.getMessageLog(maxAgeMs)) {
                try (JsonWriter objectWriter = arrayWriter.startObject()) {
                    objectWriter.addAttribute("dir", (m.received) ? "r" : "s");
                    objectWriter.addAttribute("type", m.packet.messageType);
                    objectWriter.addAttribute("typeName", MessageType.toString(m.packet.messageType));
                    objectWriter.addAttribute("data", (m.packet.data != null) ? Arrays.toString(m.packet.data) : "");
                }
            }
        }
    }

    @Override
    void writeIdImpl(String id, JsonWriter objectWriter) {
        objectWriter.addAttribute("id", Integer.parseInt(id));
    }

    @Override
    void processAction(NodeInfo nodeInfo, Map<String, String[]> requestParameters) throws Exception {
        String action = getMandatoryStringParam(requestParameters, "action");
        switch (action) {
            case "reset":
                nodeInfo.getNode().reset();
                return;
            case "test":
                String testMode = getMandatoryStringParam(requestParameters, "mode");
                testRunners.setTestMode(nodeInfo, NodeTestRunner.Mode.valueOf(testMode));
                return;
            case "pwmPeriod":
                setPwmPeriod(nodeInfo.getNode(), getMandatoryIntParam(requestParameters, "val"));
                return;
        }
        throw new IllegalArgumentException("Unknown action '" + action + "'");
    }

    static int validatePwmPeriod(int period) {
        if (period < MIN_PWM_PERIOD || period > MAX_PWM_PERIOD) {
            throw new IllegalArgumentException("pwmPeriod " + period + " is out of range "
                    + MIN_PWM_PERIOD + ".." + MAX_PWM_PERIOD);
        }
        return period;
    }

    private static void setPwmPeriod(Node node, int period) throws IOException {
        if (!node.setPwmPeriod(validatePwmPeriod(period))) {
            throw new IOException("PR2 of node " + node.getNodeId() + " does not hold " + period);
        }
    }
}
