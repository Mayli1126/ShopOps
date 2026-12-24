package com.shopops.common.error;

import java.util.Arrays;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Stable ShopOps error codes aligned with specs/errors/error-codes.json (v2.1, 62 codes).
 * Code names, groups, HTTP statuses and descriptions must not drift from the contract.
 */
public enum ErrorCode {
    VALIDATION_ERROR("VALIDATION_ERROR", "通用", 400, "请求参数、字段或结构化 Schema 校验失败"),
    UNAUTHORIZED("UNAUTHORIZED", "通用", 401, "未认证、访问令牌无效或已过期"),
    FORBIDDEN("FORBIDDEN", "通用", 403, "已认证但无权限执行该操作"),
    CROSS_STORE_ACCESS("CROSS_STORE_ACCESS", "通用", 403, "跨店铺或跨租户访问被拒绝，并写审计"),
    NOT_FOUND("NOT_FOUND", "通用", 404, "资源不存在或对当前调用方不可见"),
    RATE_LIMITED("RATE_LIMITED", "通用", 429, "请求过于频繁，触发限流"),
    NOT_IMPLEMENTED("NOT_IMPLEMENTED", "通用", 501, "接口或能力尚未实现"),
    INTERNAL_ERROR("INTERNAL_ERROR", "通用", 500, "服务内部错误"),
    STATE_CONFLICT("STATE_CONFLICT", "并发/幂等", 409, "当前业务状态不允许该操作或非法状态转换"),
    VERSION_CONFLICT("VERSION_CONFLICT", "并发/幂等", 409, "乐观锁版本不匹配"),
    IDEMPOTENCY_CONFLICT("IDEMPOTENCY_CONFLICT", "并发/幂等", 409, "同一幂等键对应不同请求体或参数"),
    REQUEST_IN_PROGRESS("REQUEST_IN_PROGRESS", "并发/幂等", 409, "同一幂等键请求正在处理中，可携带 Retry-After 重试"),
    DUPLICATE_REQUEST("DUPLICATE_REQUEST", "并发/幂等", 409, "重复请求已被识别，未重复产生业务副作用"),
    APPROVAL_REQUIRED("APPROVAL_REQUIRED", "审批/确认", 409, "高风险动作必须先通过审批提案"),
    CONFIRMATION_REQUIRED("CONFIRMATION_REQUIRED", "审批/确认", 409, "中风险动作必须先通过确认"),
    APPROVAL_EXPIRED("APPROVAL_EXPIRED", "审批/确认", 409, "审批/确认单已过期"),
    APPROVAL_PARAMS_CHANGED("APPROVAL_PARAMS_CHANGED", "审批/确认", 409, "审批参数哈希或业务版本已变化，原审批失效"),
    APPROVAL_CONSUMED("APPROVAL_CONSUMED", "审批/确认", 409, "审批单已被消费，不能重复执行"),
    APPROVAL_REJECTED("APPROVAL_REJECTED", "审批/确认", 409, "审批/确认已被拒绝"),
    APPROVAL_REVISION_REQUESTED("APPROVAL_REVISION_REQUESTED", "审批/确认", 409, "审批人要求修改，当前审批已终止"),
    APPROVAL_EXECUTION_FAILED("APPROVAL_EXECUTION_FAILED", "审批/确认", 409, "审批通过后的领域执行失败"),
    SELF_APPROVAL_FORBIDDEN("SELF_APPROVAL_FORBIDDEN", "审批/确认", 403, "高风险审批申请人不能审批自己发起的动作"),
    PRODUCT_NOT_ONLINE("PRODUCT_NOT_ONLINE", "商品", 404, "商品未上架或已删除，不能展示或购买"),
    PRODUCT_COMPLIANCE_FAILED("PRODUCT_COMPLIANCE_FAILED", "商品", 422, "商品合规检查未通过"),
    PRODUCT_VERSION_CONFLICT("PRODUCT_VERSION_CONFLICT", "商品", 409, "商品内容版本与预期不一致或不可用于当前操作"),
    MIXED_STORE_CART("MIXED_STORE_CART", "商品", 422, "购物车或结算包含多个店铺，不能合并下单"),
    CART_ITEM_INVALID("CART_ITEM_INVALID", "商品", 422, "购物车条目对应商品/SKU 已失效或库存不足"),
    INVENTORY_INSUFFICIENT("INVENTORY_INSUFFICIENT", "库存", 409, "可用库存不足，数据库条件更新未命中"),
    INVENTORY_INCONSISTENT("INVENTORY_INCONSISTENT", "库存", 409, "库存行与流水或不变量不一致"),
    PAYMENT_TIMEOUT("PAYMENT_TIMEOUT", "订单/支付", 409, "订单已超过支付期限"),
    PAYMENT_NOT_ALLOWED("PAYMENT_NOT_ALLOWED", "订单/支付", 409, "当前订单状态或支付尝试不允许支付"),
    ORDER_NOT_PAYABLE("ORDER_NOT_PAYABLE", "订单/支付", 409, "订单当前不是可支付状态"),
    ORDER_NOT_CANCELLABLE("ORDER_NOT_CANCELLABLE", "订单/支付", 409, "订单当前不允许取消"),
    ADDRESS_NOT_CHANGEABLE("ADDRESS_NOT_CHANGEABLE", "订单/支付", 409, "订单已发货或状态不允许修改地址"),
    REFUND_NOT_ELIGIBLE("REFUND_NOT_ELIGIBLE", "退款/售后", 422, "订单/明细不符合退款或退货资格"),
    REFUND_AMOUNT_EXCEEDED("REFUND_AMOUNT_EXCEEDED", "退款/售后", 422, "退款金额超过可退上限"),
    REFUND_STATE_CONFLICT("REFUND_STATE_CONFLICT", "退款/售后", 409, "退款单当前状态不允许该操作"),
    REFUND_IN_PROGRESS("REFUND_IN_PROGRESS", "退款/售后", 409, "存在进行中的退款单，拒绝发货等冲突动作"),
    INSPECTION_PENDING("INSPECTION_PENDING", "退款/售后", 409, "退货质检尚未完成"),
    INSPECTION_FAILED("INSPECTION_FAILED", "退款/售后", 409, "退货质检未通过，按规则不退款或回库"),
    ACTIVITY_NOT_STARTED("ACTIVITY_NOT_STARTED", "营销", 409, "秒杀活动尚未开始"),
    ACTIVITY_ENDED("ACTIVITY_ENDED", "营销", 409, "秒杀活动已结束"),
    ACTIVITY_PAUSED("ACTIVITY_PAUSED", "营销", 409, "秒杀活动已暂停"),
    ACTIVITY_SOLD_OUT("ACTIVITY_SOLD_OUT", "营销", 409, "秒杀活动库存已售罄"),
    ACTIVITY_UNAVAILABLE("ACTIVITY_UNAVAILABLE", "营销", 503, "秒杀提示缓存重建或显式压力保护期间暂不可用；不表示活动不存在或已结束"),
    PURCHASE_LIMIT_EXCEEDED("PURCHASE_LIMIT_EXCEEDED", "营销", 409, "超过每人限购数量"),
    COUPON_UNAVAILABLE("COUPON_UNAVAILABLE", "营销", 409, "优惠券当前不可领取或不可使用"),
    COUPON_LIMIT_EXCEEDED("COUPON_LIMIT_EXCEEDED", "营销", 409, "超过优惠券每人累计领取上限"),
    COUPON_EXPIRED("COUPON_EXPIRED", "营销", 409, "优惠券已过期"),
    FILE_INVALID("FILE_INVALID", "文件/导入", 422, "上传文件格式、大小、行数或内容校验失败"),
    IMPORT_CONFLICT("IMPORT_CONFLICT", "文件/导入", 409, "导入数据与已有批次或日期冲突"),
    IMPORT_REJECTED("IMPORT_REJECTED", "文件/导入", 422, "导入批次被校验拒绝或拒绝策略要求整批拒绝"),
    TOOL_NOT_FOUND("TOOL_NOT_FOUND", "工具/模型", 404, "工具未在 Tool Registry 中注册"),
    TOOL_TIMEOUT("TOOL_TIMEOUT", "工具/模型", 504, "工具调用超时"),
    TOOL_FAILED("TOOL_FAILED", "工具/模型", 502, "工具执行失败"),
    MODEL_FAILED("MODEL_FAILED", "工具/模型", 502, "模型调用失败"),
    MODEL_TIMEOUT("MODEL_TIMEOUT", "工具/模型", 504, "模型调用超时"),
    MODEL_FORMAT("MODEL_FORMAT", "工具/模型", 502, "模型输出不符合约定的结构化 Schema"),
    DELEGATION_EXPIRED("DELEGATION_EXPIRED", "工具/模型", 401, "运行级委托令牌无效或已过期"),
    WEBHOOK_SIGNATURE_INVALID("WEBHOOK_SIGNATURE_INVALID", "工具/模型", 401, "回调签名、时间戳或事件 ID 校验失败"),
    RAG_NO_ANSWER("RAG_NO_ANSWER", "RAG/知识", 422, "知识检索没有可靠答案"),
    RAG_CITATION("RAG_CITATION", "RAG/知识", 422, "结论缺少可支撑引用或引用与检索片段不一致");

    private final String code;
    private final String group;
    private final int httpStatus;
    private final String description;

    ErrorCode(String code, String group, int httpStatus, String description) {
        this.code = code;
        this.group = group;
        this.httpStatus = httpStatus;
        this.description = description;
    }

    public String code() { return code; }
    public String group() { return group; }
    public int httpStatus() { return httpStatus; }
    public String description() { return description; }

    private static final Map<String, ErrorCode> BY_CODE = Arrays.stream(values())
            .collect(Collectors.toUnmodifiableMap(ErrorCode::code, Function.identity()));

    public static ErrorCode fromCode(String code) {
        ErrorCode value = BY_CODE.get(code);
        if (value == null) {
            throw new IllegalArgumentException("Unknown ShopOps error code: " + code);
        }
        return value;
    }
}
