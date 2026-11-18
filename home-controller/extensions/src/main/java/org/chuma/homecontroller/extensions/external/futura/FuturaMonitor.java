package org.chuma.homecontroller.extensions.external.futura;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.chuma.homecontroller.extensions.external.AbstractStateMonitor;

public class FuturaMonitor extends AbstractStateMonitor<State> {
    private static final Logger log = LoggerFactory.getLogger(FuturaMonitor.class.getName());
    final FuturaController controller;

    public FuturaMonitor(String ipAddress, int refreshIntervalMs, int fastRateDurationMs, int idleRefreshIntervalMs) {
        super("FuturaMonitor", refreshIntervalMs, fastRateDurationMs, idleRefreshIntervalMs);
        log.info("Creating FuturaMonitor for {}", ipAddress);
        this.controller = new FuturaController(ipAddress);
    }

    /**
     * Shares the monitor's connection, the unit accepts only one.
     */
    public FuturaController getController() {
        return controller;
    }

    @Override
    protected State getStateImpl(boolean firstRefresh) {
        try {
            long startTime = 0;
            if (log.isTraceEnabled()) {
                startTime = System.currentTimeMillis();
            }
            log.debug("refreshing Futura state");
            State state = controller.getState();
            log.trace("done in {} ms, ventilation speed: {}", System.currentTimeMillis() - startTime, state.getVentilationSpeed());
            return state;
        } catch (Exception e) {
            log.error("Failed to refresh Futura state", e);
            return null;
        }
    }
}
