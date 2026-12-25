# ShopOps 数据来源与许可证说明（T05 基础种子）

> 适用范围：T05 基础种子（阶段 0）生成的账号、店铺、类目、商品/SKU、库存、库存策略与店铺配置。
> 生成器版本 / `seed_version`：`t05-base-v1`（默认）。
> 生成位置：`backend-java/src/main/resources/seed/`，随 `backend-java` 镜像/可执行 Jar 分发。
> 运行期零外网依赖；不包含真实用户、真实订单、真实店铺或真实 PII。

## 1. 数据来源总表

| 数据 | 来源 | 链接 | 许可证 | 下载/核对日期 | 使用方式 |
|---|---|---|---|---|---|
| 商品类目结构与价格带模式参考 | DummyJSON 公开演示数据（fake REST API） | https://dummyjson.com/ · https://github.com/Ovi/DummyJSON | MIT License（已核对仓库 README/License） | 2026-12-25（仅抽样核对 `GET /products?limit=5`；**未下载/未入库原始数据集**） | 仅参考类目拆分、标题/品牌/价格字段模式；**未复制**其商品记录、图片、评论、评分、用户名或邮箱 |
| 商品模板（48 条） | 本项目原创合成中文文本 | 本仓库 `backend-java/src/main/resources/seed/catalog/product-templates.json` | MIT License（与本仓库 `LICENSE` 一致） | 2026-12-25 | 模板 + 确定性合成变体生成 300 个商品；每条模板标注 `source=DUMMYJSON_PATTERN` 或 `SYNTHETIC` |
| 平台类目（30 个：6 根 + 24 叶） | 本项目原创合成分类 | 本仓库 `backend-java/src/main/resources/seed/catalog/categories.json` | MIT License | 2026-12-25 | 写入 `categories`，平台级、二级无环结构 |
| 商品占位图（24 个 SVG） | 本项目自绘矢量占位图（纯几何图形 + 类目中文名，无人脸/无外部素材） | 本仓库 `backend-java/src/main/resources/static/seed/placeholders/*.svg` | MIT License | 2026-12-25 | `products.images_json` 存本地相对路径 `/seed/placeholders/<leaf_key_lower>.svg`；HTTP 暴露由 T07 负责 |
| 配置默认值（66 键 / 13 类） | 项目契约 `specs/config/config-defaults.json` | 本仓库 `specs/config/config-defaults.json` | 本项目契约资产（随仓库 MIT） | 2026-12-25 | 完整快照打包为 `backend-java/src/main/resources/seed/config-defaults.json`；单测与 `specs/` 源文件逐字节比对防漂移 |
| 账号、店铺、库存、策略 | 本项目确定性生成器 | `com.shopops.seed.generator.SeedDataGenerator` | MIT License | 2026-12-25 | 固定种子 + 固定生成参数；不含真实 PII |

### 许可证原文与边界

- DummyJSON 仓库标注 **MIT License**，数据为合成/占位数据（fake REST API）。本项目只参考其商品分类模式与字段/价格带模式；**不声称商品数据全部来自 DummyJSON**，仓库内也没有保存 DummyJSON 原始数据文件。
- 本项目所有模板标题、品牌（星曜/云帆/青禾/星河，均为虚构品牌）、描述、卖点和规格选项均为自写合成文本，不使用真实品牌、真实商品图片或真实用户信息。
- 占位图为项目自绘 SVG，采用与本仓库一致的 MIT License；不包含真实个人人脸或隐私信息。

## 2. 字段映射与修改说明

| DummyJSON 参考字段 | ShopOps 模板/种子字段 | 转换/修改说明 |
|---|---|---|
| `category`（如 beauty / smartphones / furniture） | `template.category_key` → `categories.key`（6 根 24 叶） | 重新归类为中文平台类目；未直接复制 DummyJSON 类目名 |
| `title` 模式 | `template.title_base` + 合成变体词（颜色/规格） | 全部重写为合成中文标题；按 `product_title_max_chars`（默认 60）校验长度 |
| `brand` 模式 | `template.brand` | 使用 4 个虚构中文品牌，不复制真实品牌名 |
| `description` 模式 | `template.description` | 自写合成描述，不复制原文 |
| `price` 价格带模式 | `template.price_min_cents` / `price_max_cents` → `product_skus.price_cents` | 美元浮点价格仅作量级参考；本系统统一人民币分（`BIGINT *_cents`），整数计算；成本按售价 50%–75% 合成 |
| `stock` 模式 | `inventory.on_hand` | 由确定性 PRNG 在 20–200 区间生成；`reserved=0`、`locked=0` |
| `tags` 模式 | `products.selling_points_json` | 自写 3 条卖点，不复制 tags |
| `images` | 本地占位图路径 | **不使用** DummyJSON 图片；改为自绘 SVG 相对路径 |
| `reviews` / `reviewerName` / `reviewerEmail` | 不映射 | **明确丢弃**，不把任何评价者信息或真实 PII 写入种子 |

## 3. 生成参数与稳定业务键

| 参数 | 默认值 | 说明 |
|---|---|---|
| `seed_version` | `t05-base-v1` | 写入 `stores.seed_version`、流水 `trace_id`、`product_versions.snapshot_json` 元数据 |
| `random_seed` | `20261225` | 确定性 PRNG 主种子；相同参数生成相同业务分布（UUIDv7 ID 可不同） |
| `store_count` | `3` | 3 个 `store_type=DEMO` 店铺 |
| `products_per_store` | `100` | 合计 300 个商品 |
| `min_skus_per_product` / `max_skus_per_product` | `1` / `5` | 每商品 1–5 个 SKU；默认每店 300 个、合计 900 个（满足 300–1500） |

- 稳定业务键：`users.username`、`stores.name + store_type`、`store_members(store_id,user_id)`、`categories(parent_id,name)`、`products(store_id,spu_code)`、`product_skus(store_id,sku_code)`、`inventory(sku_id)`、`inventory_policies(store_id,sku_id)`、`store_configs(store_id,config_type)`、`product_versions(product_id,version_no)`。
- `spu_code` 形如 `DEMO-S1-P001`，`sku_code` 形如 `DEMO-S1-P001-S1`；前缀 `DEMO` 标识演示来源。
- 商品级来源记录：`product_versions.snapshot_json` 中写入 `seed_meta: { seed_source, seed_version, template_key, template_source }`；其中 `seed_source=template.source`（`DUMMYJSON_PATTERN` 或 `SYNTHETIC`）。
- 不修改冻结的 `specs/**`；`seed_source` 通过上述稳定键、`stores.seed_version`、版本快照与本文档追溯。

## 4. 账号与店铺口径

- 平台管理员 1 个：`platform_admin`（`platform_role=PLATFORM_ADMIN`，无店铺成员记录）。
- 3 个演示店铺，每店 4 个店铺成员：`STORE_ADMIN`（同时为 `stores.owner_id`）、`OPS`、`CS`、`APPROVER`；共 12 条 `store_members`。
- 3 个独立消费者账号（平台级全局用户，**不写 `store_members`**），可在任意 DEMO 店铺浏览/加购/下单；消费者不得拥有店铺角色。
- 合计 16 个用户，无邮箱/手机号/地址/真实姓名等 PII。
- 初始密码统一来自环境变量 `SHOPOPS_SEED_PASSWORD`（必填，缺失失败），以 BCrypt cost 12 分别加盐哈希后写入 `users.password_hash`；不写入源码、文档、日志或摘要。重跑不会重写已有账号密码。

## 5. 库存与配置约定

- 每个 SKU 生成 1 行 `inventory`（`reserved=0`、`locked=0`、`on_hand` 20–200）与 1 条初始 `inventory_logs`：
  - `change_type=SEED_INIT`、`biz_type=SEED_INIT`、`source=SEED`、`biz_id=sku_id`；
  - `delta_on_hand=on_hand`、`delta_reserved=0`、`delta_locked=0`；`before_json` 为全 0 状态、`after_json` 为当前库存状态。
  - `SEED_INIT` 仅用于种子初始库存流水，不用于业务库存变更；未修改 `specs/**`，现有 DDL 对 `change_type` 无 CHECK 限制，兼容现有表结构。
- 每个 SKU 生成 1 行 `inventory_policies`，6 个字段全部取自 `config-defaults.json` 的 `INVENTORY` 默认值（不写死裸阈值）。
- 每家店铺生成 13 条 `store_configs`（共 39 条），`config_json` 为对应 `config_type` 的 66 个默认键的平面对象，值直接来自 `config-defaults.json`。

## 6. 分发方式与复现

- 静态资源随 `backend-java` 构建打包进 Jar/镜像：`seed/catalog/*.json`、`seed/config-defaults.json`、`static/seed/placeholders/*.svg`。
- 生成逻辑位于 `com.shopops.seed`，不访问外网；`docs/data-sources.md`、`backend-java/README.md` 记录命令、参数与限制。
- 本文件同时说明：T05 仅生成基础种子（账号/店铺/类目/商品/SKU/库存/策略/配置），不生成订单、广告、工单、异常或完整模拟器数据（T19 负责）。
