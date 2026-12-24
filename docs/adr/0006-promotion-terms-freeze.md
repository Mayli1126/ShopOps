# 0006. 秒杀与优惠券条款冻结、只增不减与累计领取口径

- 状态：已接受
- 日期：2026-12-24

## 背景

秒杀活动与优惠券发布后若允许运营直接修改价格、库存、限购、时间窗或发行量，已领取/已参与用户的权益会突变，且审批绑定会失效。优惠券限领也需要明确“累计领取”还是“同时持有”，否则 MK-07 判定不确定。

## 决策

1. **秒杀发布后核心条款不可直接修改**：提交 `PUBLISH_FLASH_SALE` 后冻结价格、活动库存、限购、时间、叠加配置；审批发布成功（`SCHEDULED`）后库存已锁定，不能编辑核心条款，只能暂停/恢复/结束，或在开始前通过 `INCREASE_FLASH_SALE_STOCK` 审批增加活动库存；**不得减少**。
2. **优惠券发布后条款冻结**：发布后不可修改券类型、门槛、面额/折扣率/封顶、适用范围、每人限领、领取/使用时间窗；只能暂停/恢复/结束，或通过 `INCREASE_COUPON_QUANTITY` 审批增加 `total_quantity`。
3. **发行量只增不减**：`total_quantity` 只能增加，且增加后必须满足 `claimed_quantity <= total_quantity`（实施 B4；PRD 同步“只能增加，不能减少”）。
4. **有效券口径（唯一判据）**：`per_user_limit` 统计该用户在该券下状态为 `UNUSED`、`LOCKED`、`USED` 的记录数；`EXPIRED` 不计入。即它是**累计领取上限**，不是同时持有上限（决策 C11）。
5. 发布审批绑定核心条款与版本；条款/版本变化使审批失效；增加库存/发行量走新的 `APPROVAL` 动作（见 `action-registry.json`）；`INCREASE_COUPON_QUANTITY` 不是状态迁移（D8）。

## 被舍弃方案

- **发布后直接改券/活动条款**：破坏已领取用户权益和审批绑定，可能导致超卖/超发。
- **运营直接改 `total_quantity`/`activity_stock`**：绕过审批与审计。
- **发行量允许减少（即便不低于已领取）**：与“只增不减”更安全规则冲突，PRD 已修订（B4）。
- **限领按“当前持有数量”计算**：已使用/锁定的券会释放名额，用户可反复领取，与 C11 相反。

## 影响 / 关联契约与验收编号

- 契约：PRD §3.8.1/§3.8.2；实施文档 §4.6、§4.7、§5.5.1、§5.5.2、§6.4.1；决策记录 B4、C11；`action-registry.json` 的 `PUBLISH_FLASH_SALE`/`INCREASE_FLASH_SALE_STOCK`/`PUBLISH_COUPON`/`INCREASE_COUPON_QUANTITY`；`business-states.json` 的 `flash_sale_activity`/`coupon`/`user_coupon`。
- 验收：MK-01、MK-02、MK-07、MK-08、MK-10、G-02a。
