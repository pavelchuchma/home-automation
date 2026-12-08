package org.chuma.homecontroller.extensions.external.inverter;

import java.util.HashMap;
import java.util.Map;

import org.chuma.homecontroller.controller.persistence.StateMap;

/**
 * State map kept in memory, for tests.
 */
class MemoryStateMap implements StateMap {
    final Map<String, String> map = new HashMap<>();

    @Override
    public void setValue(String key, int value) {
        map.put(key, Integer.toString(value));
    }

    @Override
    public void setValue(String key, String value) {
        map.put(key, value);
    }

    @Override
    public void removeValue(String key) {
        map.remove(key);
    }

    @Override
    public Integer getValue(String key) {
        return map.containsKey(key) ? Integer.valueOf(map.get(key)) : null;
    }

    @Override
    public String getString(String key) {
        return map.get(key);
    }
}
