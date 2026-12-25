package com.shopops.approval.service;

import com.shopops.approval.dto.ActionCatalogResponse;
import com.shopops.authz.Permission;
import com.shopops.authz.StoreAuthzService;
import com.shopops.common.error.ApiException;
import com.shopops.common.error.ErrorCode;
import org.springframework.stereotype.Service;

@Service
public class ActionCatalogService {
    private final ActionRegistry actionRegistry;
    private final ActionHandlerRegistry handlerRegistry;
    private final StoreAuthzService authzService;

    public ActionCatalogService(ActionRegistry actionRegistry,
                                ActionHandlerRegistry handlerRegistry,
                                StoreAuthzService authzService) {
        this.actionRegistry = actionRegistry;
        this.handlerRegistry = handlerRegistry;
        this.authzService = authzService;
    }

    public ActionCatalogResponse catalog(String userId, String storeId) {
        if (!authzService.hasPermission(userId, storeId, Permission.OPS_READ)) {
            throw new ApiException(ErrorCode.FORBIDDEN, "无权读取动作目录");
        }
        var actions = actionRegistry.actions().stream()
                .map(action -> new ActionCatalogResponse.Item(
                        action.actionType(),
                        action.mode(),
                        action.requiredRoles(),
                        action.bizType(),
                        action.humanDirectAllowed(),
                        ActionRegistry.riskLevel(action.mode()),
                        action.paramsSchema(),
                        action.prehookInjectedFields(),
                        action.pendingObjectState(),
                        handlerRegistry.isAvailable(action.actionType())))
                .toList();
        var directActions = actionRegistry.directActions().stream()
                .map(item -> new ActionCatalogResponse.DirectItem(
                        item.id(),
                        item.kind(),
                        item.description(),
                        item.requiredRoles(),
                        item.sourceClause()))
                .toList();
        return new ActionCatalogResponse(actions, directActions);
    }
}
