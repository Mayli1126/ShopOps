# ADR 0014：演示重置采用 Java/Python 两阶段跨库协议与 `reset_batches` 唯一状态记录

## 状态

已接受

## 背景

业务库 `shopops` 归 Java，Agent 库 `shopops_agent` 归 Python；演示重置必须同时清理两库，但任一阶段失败不能留下不可判定的“半重置”，也不能让 Python 绕过权限直连业务库或误删 EVAL 店铺。

## 决策

重置仅允许 `store_type=DEMO` 且环境为 `dev/test/demo` 并校验开关。阶段 A 由 Java `POST /api/ops/simulator/reset` 重置 `shopops` 并先写 `reset_batches(batch_id, status=STARTED, scope)`；阶段 B 由 Python `POST /api/agent/admin/reset` 按 `{batch_id, store_ids[]}` 清理 `shopops_agent` 中白名单 DEMO 店铺数据，不触碰评测数据集/结果。`store_ids` 由 Java 从 `stores.store_type=DEMO` 校验后传入；所有 `reset_batches` 状态只能由 Java 写，Python 成功或失败都必须回调 `POST /api/ops/simulator/reset/{batchId}/agent-result`。A 失败回滚置 `FAILED` 不执行 B；B 失败置 `AGENT_PENDING` 只重试 B；两阶段完成置 `COMPLETED`；`status != COMPLETED` 即半重置。

## 被舍弃方案

提供单个接口直接跨库删除或让 Python 直连 `shopops` 改状态；按环境无白名单全库清理；重置时物理删除 EVAL/REAL 店铺；以“接口返回成功”代替 `reset_batches.status=COMPLETED` 判据。

## 影响/关联契约与验收编号

关联 IMP §3.2.9、§8.5、§13.1-§13.5；PRD §3.14；验收 G-10、M-12；任务 T19、T29、T33；修订决策记录 D11。
