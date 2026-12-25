package com.shopops.approval.service;

import com.shopops.approval.spi.ActionHandler;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Resolves registered ActionHandler beans. Production T11 has none (all actions report
 * executor_available=false and proposals return 501); tests register mock handlers under the test
 * profile only.
 */
@Service
public class ActionHandlerRegistry {
    private final Map<String, ActionHandler> handlers;

    public ActionHandlerRegistry(List<ActionHandler> handlerBeans, ActionRegistry actionRegistry) {
        Map<String, ActionHandler> map = new LinkedHashMap<>();
        for (ActionHandler handler : handlerBeans) {
            String actionType = handler.actionType();
            if (actionType == null || actionRegistry.find(actionType).isEmpty()) {
                throw new IllegalStateException("ActionHandler registered unknown action_type: " + actionType);
            }
            if (map.put(actionType, handler) != null) {
                throw new IllegalStateException("Duplicate ActionHandler for action_type: " + actionType);
            }
        }
        this.handlers = Collections.unmodifiableMap(map);
    }

    public Optional<ActionHandler> find(String actionType) {
        return Optional.ofNullable(actionType == null ? null : handlers.get(actionType));
    }

    public boolean isAvailable(String actionType) {
        return actionType != null && handlers.containsKey(actionType);
    }

    public Set<String> availableActionTypes() {
        return handlers.keySet();
    }
}
