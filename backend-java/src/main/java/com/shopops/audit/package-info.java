/**
 * 审计域：审计写入/查询、敏感字段脱敏；不负责修改业务数据。T02 仅含 append-only 基础骨架。
 * <p>Boundary source: implementation doc §2.7. T02 creates this package skeleton only;
 * business endpoints are implemented by later tasks (T06+).
 */
package com.shopops.audit;
