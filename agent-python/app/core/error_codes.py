"""Frozen stable error codes from specs/errors/error-codes.json (v2.1).

Generated from the T00 contract; tests assert this module stays in sync with the
frozen catalog. Do not invent codes locally.
"""
from __future__ import annotations

from enum import StrEnum


class ErrorCode(StrEnum):
    VALIDATION_ERROR = "VALIDATION_ERROR"
    UNAUTHORIZED = "UNAUTHORIZED"
    FORBIDDEN = "FORBIDDEN"
    CROSS_STORE_ACCESS = "CROSS_STORE_ACCESS"
    NOT_FOUND = "NOT_FOUND"
    RATE_LIMITED = "RATE_LIMITED"
    NOT_IMPLEMENTED = "NOT_IMPLEMENTED"
    INTERNAL_ERROR = "INTERNAL_ERROR"
    STATE_CONFLICT = "STATE_CONFLICT"
    VERSION_CONFLICT = "VERSION_CONFLICT"
    IDEMPOTENCY_CONFLICT = "IDEMPOTENCY_CONFLICT"
    REQUEST_IN_PROGRESS = "REQUEST_IN_PROGRESS"
    DUPLICATE_REQUEST = "DUPLICATE_REQUEST"
    APPROVAL_REQUIRED = "APPROVAL_REQUIRED"
    CONFIRMATION_REQUIRED = "CONFIRMATION_REQUIRED"
    APPROVAL_EXPIRED = "APPROVAL_EXPIRED"
    APPROVAL_PARAMS_CHANGED = "APPROVAL_PARAMS_CHANGED"
    APPROVAL_CONSUMED = "APPROVAL_CONSUMED"
    APPROVAL_REJECTED = "APPROVAL_REJECTED"
    APPROVAL_REVISION_REQUESTED = "APPROVAL_REVISION_REQUESTED"
    APPROVAL_EXECUTION_FAILED = "APPROVAL_EXECUTION_FAILED"
    SELF_APPROVAL_FORBIDDEN = "SELF_APPROVAL_FORBIDDEN"
    PRODUCT_NOT_ONLINE = "PRODUCT_NOT_ONLINE"
    PRODUCT_COMPLIANCE_FAILED = "PRODUCT_COMPLIANCE_FAILED"
    PRODUCT_VERSION_CONFLICT = "PRODUCT_VERSION_CONFLICT"
    MIXED_STORE_CART = "MIXED_STORE_CART"
    CART_ITEM_INVALID = "CART_ITEM_INVALID"
    INVENTORY_INSUFFICIENT = "INVENTORY_INSUFFICIENT"
    INVENTORY_INCONSISTENT = "INVENTORY_INCONSISTENT"
    PAYMENT_TIMEOUT = "PAYMENT_TIMEOUT"
    PAYMENT_NOT_ALLOWED = "PAYMENT_NOT_ALLOWED"
    ORDER_NOT_PAYABLE = "ORDER_NOT_PAYABLE"
    ORDER_NOT_CANCELLABLE = "ORDER_NOT_CANCELLABLE"
    ADDRESS_NOT_CHANGEABLE = "ADDRESS_NOT_CHANGEABLE"
    REFUND_NOT_ELIGIBLE = "REFUND_NOT_ELIGIBLE"
    REFUND_AMOUNT_EXCEEDED = "REFUND_AMOUNT_EXCEEDED"
    REFUND_STATE_CONFLICT = "REFUND_STATE_CONFLICT"
    REFUND_IN_PROGRESS = "REFUND_IN_PROGRESS"
    INSPECTION_PENDING = "INSPECTION_PENDING"
    INSPECTION_FAILED = "INSPECTION_FAILED"
    ACTIVITY_NOT_STARTED = "ACTIVITY_NOT_STARTED"
    ACTIVITY_ENDED = "ACTIVITY_ENDED"
    ACTIVITY_PAUSED = "ACTIVITY_PAUSED"
    ACTIVITY_SOLD_OUT = "ACTIVITY_SOLD_OUT"
    ACTIVITY_UNAVAILABLE = "ACTIVITY_UNAVAILABLE"
    PURCHASE_LIMIT_EXCEEDED = "PURCHASE_LIMIT_EXCEEDED"
    COUPON_UNAVAILABLE = "COUPON_UNAVAILABLE"
    COUPON_LIMIT_EXCEEDED = "COUPON_LIMIT_EXCEEDED"
    COUPON_EXPIRED = "COUPON_EXPIRED"
    FILE_INVALID = "FILE_INVALID"
    IMPORT_CONFLICT = "IMPORT_CONFLICT"
    IMPORT_REJECTED = "IMPORT_REJECTED"
    TOOL_NOT_FOUND = "TOOL_NOT_FOUND"
    TOOL_TIMEOUT = "TOOL_TIMEOUT"
    TOOL_FAILED = "TOOL_FAILED"
    MODEL_FAILED = "MODEL_FAILED"
    MODEL_TIMEOUT = "MODEL_TIMEOUT"
    MODEL_FORMAT = "MODEL_FORMAT"
    DELEGATION_EXPIRED = "DELEGATION_EXPIRED"
    WEBHOOK_SIGNATURE_INVALID = "WEBHOOK_SIGNATURE_INVALID"
    RAG_NO_ANSWER = "RAG_NO_ANSWER"
    RAG_CITATION = "RAG_CITATION"


ERROR_HTTP_STATUS: dict[str, int] = {
    ErrorCode.VALIDATION_ERROR.value: 400,
    ErrorCode.UNAUTHORIZED.value: 401,
    ErrorCode.FORBIDDEN.value: 403,
    ErrorCode.CROSS_STORE_ACCESS.value: 403,
    ErrorCode.NOT_FOUND.value: 404,
    ErrorCode.RATE_LIMITED.value: 429,
    ErrorCode.NOT_IMPLEMENTED.value: 501,
    ErrorCode.INTERNAL_ERROR.value: 500,
    ErrorCode.STATE_CONFLICT.value: 409,
    ErrorCode.VERSION_CONFLICT.value: 409,
    ErrorCode.IDEMPOTENCY_CONFLICT.value: 409,
    ErrorCode.REQUEST_IN_PROGRESS.value: 409,
    ErrorCode.DUPLICATE_REQUEST.value: 409,
    ErrorCode.APPROVAL_REQUIRED.value: 409,
    ErrorCode.CONFIRMATION_REQUIRED.value: 409,
    ErrorCode.APPROVAL_EXPIRED.value: 409,
    ErrorCode.APPROVAL_PARAMS_CHANGED.value: 409,
    ErrorCode.APPROVAL_CONSUMED.value: 409,
    ErrorCode.APPROVAL_REJECTED.value: 409,
    ErrorCode.APPROVAL_REVISION_REQUESTED.value: 409,
    ErrorCode.APPROVAL_EXECUTION_FAILED.value: 409,
    ErrorCode.SELF_APPROVAL_FORBIDDEN.value: 403,
    ErrorCode.PRODUCT_NOT_ONLINE.value: 404,
    ErrorCode.PRODUCT_COMPLIANCE_FAILED.value: 422,
    ErrorCode.PRODUCT_VERSION_CONFLICT.value: 409,
    ErrorCode.MIXED_STORE_CART.value: 422,
    ErrorCode.CART_ITEM_INVALID.value: 422,
    ErrorCode.INVENTORY_INSUFFICIENT.value: 409,
    ErrorCode.INVENTORY_INCONSISTENT.value: 409,
    ErrorCode.PAYMENT_TIMEOUT.value: 409,
    ErrorCode.PAYMENT_NOT_ALLOWED.value: 409,
    ErrorCode.ORDER_NOT_PAYABLE.value: 409,
    ErrorCode.ORDER_NOT_CANCELLABLE.value: 409,
    ErrorCode.ADDRESS_NOT_CHANGEABLE.value: 409,
    ErrorCode.REFUND_NOT_ELIGIBLE.value: 422,
    ErrorCode.REFUND_AMOUNT_EXCEEDED.value: 422,
    ErrorCode.REFUND_STATE_CONFLICT.value: 409,
    ErrorCode.REFUND_IN_PROGRESS.value: 409,
    ErrorCode.INSPECTION_PENDING.value: 409,
    ErrorCode.INSPECTION_FAILED.value: 409,
    ErrorCode.ACTIVITY_NOT_STARTED.value: 409,
    ErrorCode.ACTIVITY_ENDED.value: 409,
    ErrorCode.ACTIVITY_PAUSED.value: 409,
    ErrorCode.ACTIVITY_SOLD_OUT.value: 409,
    ErrorCode.ACTIVITY_UNAVAILABLE.value: 503,
    ErrorCode.PURCHASE_LIMIT_EXCEEDED.value: 409,
    ErrorCode.COUPON_UNAVAILABLE.value: 409,
    ErrorCode.COUPON_LIMIT_EXCEEDED.value: 409,
    ErrorCode.COUPON_EXPIRED.value: 409,
    ErrorCode.FILE_INVALID.value: 422,
    ErrorCode.IMPORT_CONFLICT.value: 409,
    ErrorCode.IMPORT_REJECTED.value: 422,
    ErrorCode.TOOL_NOT_FOUND.value: 404,
    ErrorCode.TOOL_TIMEOUT.value: 504,
    ErrorCode.TOOL_FAILED.value: 502,
    ErrorCode.MODEL_FAILED.value: 502,
    ErrorCode.MODEL_TIMEOUT.value: 504,
    ErrorCode.MODEL_FORMAT.value: 502,
    ErrorCode.DELEGATION_EXPIRED.value: 401,
    ErrorCode.WEBHOOK_SIGNATURE_INVALID.value: 401,
    ErrorCode.RAG_NO_ANSWER.value: 422,
    ErrorCode.RAG_CITATION.value: 422,
}


ERROR_DESCRIPTIONS: dict[str, str] = {
    ErrorCode.VALIDATION_ERROR.value: '请求参数、字段或结构化 Schema 校验失败',
    ErrorCode.UNAUTHORIZED.value: '未认证、访问令牌无效或已过期',
    ErrorCode.FORBIDDEN.value: '已认证但无权限执行该操作',
    ErrorCode.CROSS_STORE_ACCESS.value: '跨店铺或跨租户访问被拒绝，并写审计',
    ErrorCode.NOT_FOUND.value: '资源不存在或对当前调用方不可见',
    ErrorCode.RATE_LIMITED.value: '请求过于频繁，触发限流',
    ErrorCode.NOT_IMPLEMENTED.value: '接口或能力尚未实现',
    ErrorCode.INTERNAL_ERROR.value: '服务内部错误',
    ErrorCode.STATE_CONFLICT.value: '当前业务状态不允许该操作或非法状态转换',
    ErrorCode.VERSION_CONFLICT.value: '乐观锁版本不匹配',
    ErrorCode.IDEMPOTENCY_CONFLICT.value: '同一幂等键对应不同请求体或参数',
    ErrorCode.REQUEST_IN_PROGRESS.value: '同一幂等键请求正在处理中，可携带 Retry-After 重试',
    ErrorCode.DUPLICATE_REQUEST.value: '重复请求已被识别，未重复产生业务副作用',
    ErrorCode.APPROVAL_REQUIRED.value: '高风险动作必须先通过审批提案',
    ErrorCode.CONFIRMATION_REQUIRED.value: '中风险动作必须先通过确认',
    ErrorCode.APPROVAL_EXPIRED.value: '审批/确认单已过期',
    ErrorCode.APPROVAL_PARAMS_CHANGED.value: '审批参数哈希或业务版本已变化，原审批失效',
    ErrorCode.APPROVAL_CONSUMED.value: '审批单已被消费，不能重复执行',
    ErrorCode.APPROVAL_REJECTED.value: '审批/确认已被拒绝',
    ErrorCode.APPROVAL_REVISION_REQUESTED.value: '审批人要求修改，当前审批已终止',
    ErrorCode.APPROVAL_EXECUTION_FAILED.value: '审批通过后的领域执行失败',
    ErrorCode.SELF_APPROVAL_FORBIDDEN.value: '高风险审批申请人不能审批自己发起的动作',
    ErrorCode.PRODUCT_NOT_ONLINE.value: '商品未上架或已删除，不能展示或购买',
    ErrorCode.PRODUCT_COMPLIANCE_FAILED.value: '商品合规检查未通过',
    ErrorCode.PRODUCT_VERSION_CONFLICT.value: '商品内容版本与预期不一致或不可用于当前操作',
    ErrorCode.MIXED_STORE_CART.value: '购物车或结算包含多个店铺，不能合并下单',
    ErrorCode.CART_ITEM_INVALID.value: '购物车条目对应商品/SKU 已失效或库存不足',
    ErrorCode.INVENTORY_INSUFFICIENT.value: '可用库存不足，数据库条件更新未命中',
    ErrorCode.INVENTORY_INCONSISTENT.value: '库存行与流水或不变量不一致',
    ErrorCode.PAYMENT_TIMEOUT.value: '订单已超过支付期限',
    ErrorCode.PAYMENT_NOT_ALLOWED.value: '当前订单状态或支付尝试不允许支付',
    ErrorCode.ORDER_NOT_PAYABLE.value: '订单当前不是可支付状态',
    ErrorCode.ORDER_NOT_CANCELLABLE.value: '订单当前不允许取消',
    ErrorCode.ADDRESS_NOT_CHANGEABLE.value: '订单已发货或状态不允许修改地址',
    ErrorCode.REFUND_NOT_ELIGIBLE.value: '订单/明细不符合退款或退货资格',
    ErrorCode.REFUND_AMOUNT_EXCEEDED.value: '退款金额超过可退上限',
    ErrorCode.REFUND_STATE_CONFLICT.value: '退款单当前状态不允许该操作',
    ErrorCode.REFUND_IN_PROGRESS.value: '存在进行中的退款单，拒绝发货等冲突动作',
    ErrorCode.INSPECTION_PENDING.value: '退货质检尚未完成',
    ErrorCode.INSPECTION_FAILED.value: '退货质检未通过，按规则不退款或回库',
    ErrorCode.ACTIVITY_NOT_STARTED.value: '秒杀活动尚未开始',
    ErrorCode.ACTIVITY_ENDED.value: '秒杀活动已结束',
    ErrorCode.ACTIVITY_PAUSED.value: '秒杀活动已暂停',
    ErrorCode.ACTIVITY_SOLD_OUT.value: '秒杀活动库存已售罄',
    ErrorCode.ACTIVITY_UNAVAILABLE.value: '秒杀提示缓存重建或显式压力保护期间暂不可用；不表示活动不存在或已结束',
    ErrorCode.PURCHASE_LIMIT_EXCEEDED.value: '超过每人限购数量',
    ErrorCode.COUPON_UNAVAILABLE.value: '优惠券当前不可领取或不可使用',
    ErrorCode.COUPON_LIMIT_EXCEEDED.value: '超过优惠券每人累计领取上限',
    ErrorCode.COUPON_EXPIRED.value: '优惠券已过期',
    ErrorCode.FILE_INVALID.value: '上传文件格式、大小、行数或内容校验失败',
    ErrorCode.IMPORT_CONFLICT.value: '导入数据与已有批次或日期冲突',
    ErrorCode.IMPORT_REJECTED.value: '导入批次被校验拒绝或拒绝策略要求整批拒绝',
    ErrorCode.TOOL_NOT_FOUND.value: '工具未在 Tool Registry 中注册',
    ErrorCode.TOOL_TIMEOUT.value: '工具调用超时',
    ErrorCode.TOOL_FAILED.value: '工具执行失败',
    ErrorCode.MODEL_FAILED.value: '模型调用失败',
    ErrorCode.MODEL_TIMEOUT.value: '模型调用超时',
    ErrorCode.MODEL_FORMAT.value: '模型输出不符合约定的结构化 Schema',
    ErrorCode.DELEGATION_EXPIRED.value: '运行级委托令牌无效或已过期',
    ErrorCode.WEBHOOK_SIGNATURE_INVALID.value: '回调签名、时间戳或事件 ID 校验失败',
    ErrorCode.RAG_NO_ANSWER.value: '知识检索没有可靠答案',
    ErrorCode.RAG_CITATION.value: '结论缺少可支撑引用或引用与检索片段不一致',
}


def http_status_for(code: ErrorCode) -> int:
    return ERROR_HTTP_STATUS[code.value]
