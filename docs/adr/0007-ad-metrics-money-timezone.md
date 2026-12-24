# 0007. 广告上报口径、金额舍入与时区规则

- 状态：已接受
- 日期：2026-12-24

## 背景

广告数据来自模拟广告平台上报，不是内部订单归因结果；若把广告收入与订单 GMV 强行对账会产生虚假归因。金额、分摊、舍入和业务日期若无确定性规则，前后端/评测与并发测试都会出现不一致。

## 决策

1. **广告指标为模拟平台上报口径**：`ad_metrics_daily` 按活动+日期聚合，`stat_date` 为店铺时区的业务日期；v1 不把 `revenue_cents` 与内部订单 GMV 做归因对账，页面与文档必须标注口径。
2. **指标公式固定**：`CTR=clicks/impressions`、`CPC=spend/clicks`、`CVR=conversions/clicks`、`ROAS=revenue/spend`；分母为 0 返回 `null` 并标记（`NO_IMPRESSIONS`/`NO_CLICKS`/`NO_SPEND`），不除零、不伪造 0。
3. **金额统一整数分**：数据库 `BIGINT *_cents`，禁止浮点数存钱；单行金额整数乘法；订单 `total_item_cents = Σ line_amount`，`payable_cents = total_item_cents - discount_cents + freight_cents >= 0`。
4. **优惠券分摊与舍入确定性**：按适用明细 `line_amount_cents` 比例使用最大余数法分摊，余数相等按 `order_item.id` 升序稳定分配，确保分摊之和严格等于优惠总额；舍入半入到分，不得产生负金额。
5. **时间统一 UTC**：数据库 `DATETIME(3)`，接口 ISO 8601；所有超时/过期以服务端 UTC 为准；前端按店铺/用户时区展示；演示默认 `Asia/Shanghai`。
6. 金额、日期、时区与广告口径的测试固定，不使用不可控 `now()` 分支（评测使用 `X-Simulated-Now`/固定时钟，仅评测/profile 注入）。

## 被舍弃方案

- **用浮点数存储/计算金额**：舍入漂移、无法保证分摊和相等。
- **广告收入与订单 GMV 自动归因对账**：v1 无归因表，属于伪造业务事实。
- **业务时间按服务器本地时区或客户端时间**：跨时区/评测不可复现，超时判断可被客户端操控。
- **按行独立四舍五入分摊优惠**：分摊之和可能不等于优惠总额，违反金额不变量。

## 影响 / 关联契约与验收编号

- 契约：PRD §3.4.1、§5.3；实施文档 §1.2、§1.3、§2.5.3、§5.3、§5.6、§5.9；`config-defaults.json` 的金额/广告/时区相关阈值；`shopops.draft.sql` 的 `*_cents BIGINT` 与 `DATE`/`DATETIME(3)`。
- 验收：A-03、A-04、A-06、M-03、M-10、G-10（数据可复现）。
