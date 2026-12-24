# 0005. 库存锁定、履约与退款分离、整项退款与质检

- 状态：已接受
- 日期：2026-12-24

## 背景

活动库存需要在发布时与普通销售隔离；订单取消/支付/发货/售后路径复杂，若把退款塞进订单状态机会产生大量非法转换和状态爆炸；部分数量退款使金额分摊与库存回库难以校验。需要冻结清晰的状态边界与回库规则。

## 决策

1. **库存口径固定**：`available = on_hand - reserved - locked`，三项非负且不变量始终成立；所有变化写 `inventory_logs`。
2. **秒杀活动库存在发布时锁定**：发布 executor 校验后在事务内 `inventory.locked += activity_stock`、写 `FLASH_LOCK`，设置 `remaining_stock`；结束释放未分配库存；抢购建单转预占，支付成功确认扣减。
3. **订单履约状态与退款状态分离**：订单 `status` 只表示 `PENDING_PAYMENT → PAID → SHIPPED → DELIVERED → COMPLETED` 或 `PENDING_PAYMENT→CANCELLED`（未支付取消/超时、或未发货全额退款成功）；退款/退货/质检/补偿有独立实体与状态机。
4. **v1 退款粒度为订单明细级整项退款**：`refund_items.quantity = order_item.quantity`，金额等于 `order_item.paid_amount_cents`；部分退款通过选择部分明细实现，不接受客户端任意数量或金额。
5. **退货退款必须质检**：`INSPECTING PASS → REFUNDING` 并回库；`FAIL → FAILED` 不退款不回库；`REFUND_ONLY` 支付退款成功后回库并取消未发货订单；`COMPENSATION` 不改变订单/库存。
6. 退款金额/运费/券退回按 §5.4 与 §5.5.2 确定性规则计算；同一订单明细不能同时存在多个未终止退款单。

## 被舍弃方案

- **订单内嵌 `REFUNDING/REFUNDED` 状态**：退款与履约阶段耦合，容易出现非法转换，订单详情无法同时表达履约+退款/质检。
- **同一明细部分数量退款**：分摊、运费和回库计算复杂，v1 不值得。
- **质检前提前退款/回库**：不符合“质检 PASS 后才退款和回库”的验收要求。
- **只做创建时检查活动库存、不发布时锁定**：普通销售与活动竞争不可解释，易超卖。

## 影响 / 关联契约与验收编号

- 契约：PRD §3.3、§3.7；实施文档 §4.2、§4.3、§4.4、§5.2、§5.4、§5.5.1、§5.10 不变量 1～4；`business-states.json` 的 `inventory` 相关流水类型、`order`、`payment`、`refund`、`return_order`。
- 验收：I-01～I-04、M-06、M-09、MK-06、G-02a（业务状态机）。
