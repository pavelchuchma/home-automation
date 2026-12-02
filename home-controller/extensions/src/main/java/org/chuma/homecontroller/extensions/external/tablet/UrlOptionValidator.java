package org.chuma.homecontroller.extensions.external.tablet;

import java.net.URI;
import java.util.Set;

import org.chuma.homecontroller.base.utils.Options;

/**
 * Rejects a new value of the given options unless it is empty or an http(s) URL with a host.
 */
public class UrlOptionValidator implements Options.OptionChangeListener {
    private final Set<String> keys;

    public UrlOptionValidator(String... keys) {
        this.keys = Set.of(keys);
    }

    @Override
    public void optionChanged(String key, String value) {
        if (keys.contains(key) && !value.trim().isEmpty()) {
            check(key, value);
        }
    }

    @Override
    public void optionsSaved(Set<String> keys) {
    }

    /**
     * @throws IllegalArgumentException naming the option when the value is not such a URL
     */
    public static URI check(String key, String value) {
        try {
            return FreeKioskClient.parseUrl(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(key + ": " + e.getMessage());
        }
    }
}
