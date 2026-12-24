-- ShopOps v2.1 shopops business database DDL draft (MySQL 8, InnoDB, utf8mb4)
-- Source: 《ShopOps 开发实施文档》v2.1 §3.1, §3.2.1-§3.2.9, §3.4; D2/D3/D4 decisions.
-- Scope: only `shopops` business tables (53 tables); no `shopops_agent` tables.
-- Draft rules: CHAR(36) UUIDv7 ids; DATETIME(3) UTC timestamps; BIGINT *_cents;
--   store_id + indexes on store business tables; version for optimistic locks;
--   nullable UNIQUE active_key on alert/anomaly tables; append-only logs;
--   CHECK constraints for deterministic state/value invariants.
-- No INSERT, no Flyway version binding, no physical foreign keys by default.
-- All tables include id/created_at/updated_at per §3.1; child business tables
-- carry store_id per §3.1 even when the summary field list omitted it.

SET NAMES utf8mb4;
SET time_zone = '+00:00';

-- ============================================================
-- 3.2.1 Identity & store (4)
-- ============================================================
CREATE TABLE users (
  id CHAR(36) NOT NULL,
  username VARCHAR(64) NOT NULL,
  password_hash VARCHAR(255) NOT NULL,
  nickname VARCHAR(128) NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
  platform_role VARCHAR(16) NOT NULL DEFAULT 'NONE',
  deleted_at DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_users_username (username),
  KEY idx_users_status (status),
  CONSTRAINT chk_users_platform_role CHECK (platform_role IN ('NONE','PLATFORM_ADMIN'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='users; soft delete deleted_at';

CREATE TABLE stores (
  id CHAR(36) NOT NULL,
  owner_id CHAR(36) NOT NULL,
  name VARCHAR(128) NOT NULL,
  timezone VARCHAR(64) NOT NULL DEFAULT 'Asia/Shanghai',
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
  store_type VARCHAR(16) NOT NULL DEFAULT 'DEMO',
  seed_version VARCHAR(64) NULL,
  eval_run_id CHAR(36) NULL COMMENT 'cross-db id -> shopops_agent.eval_runs; no FK; only EVAL stores',
  deleted_at DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_stores_owner (owner_id),
  KEY idx_stores_type_status (store_type,status),
  CONSTRAINT chk_stores_type CHECK (store_type IN ('DEMO','EVAL','REAL'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='stores; eval_run_id only for EVAL store_type';

CREATE TABLE store_members (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  user_id CHAR(36) NOT NULL,
  role VARCHAR(16) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_store_members_store_user (store_id,user_id),
  KEY idx_store_members_user (user_id),
  CONSTRAINT chk_store_members_role CHECK (role IN ('STORE_ADMIN','OPS','CS','APPROVER'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='store_members; one role per member; soft disable via status';

CREATE TABLE auth_sessions (
  id CHAR(36) NOT NULL,
  user_id CHAR(36) NOT NULL,
  refresh_token_hash VARCHAR(255) NOT NULL,
  expires_at DATETIME(3) NOT NULL,
  revoked_at DATETIME(3) NULL,
  last_used_at DATETIME(3) NULL,
  user_agent VARCHAR(512) NULL,
  ip VARCHAR(64) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_auth_sessions_refresh_hash (refresh_token_hash),
  KEY idx_auth_sessions_user (user_id),
  KEY idx_auth_sessions_expires (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='auth_sessions';

-- ============================================================
-- 3.2.2 Catalog (5)
-- ============================================================
CREATE TABLE categories (
  id CHAR(36) NOT NULL,
  name VARCHAR(128) NOT NULL,
  parent_id CHAR(36) NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
  sort_no INT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_categories_parent (parent_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='categories; platform-level';

CREATE TABLE products (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  spu_code VARCHAR(64) NOT NULL,
  category_id CHAR(36) NOT NULL,
  title VARCHAR(255) NOT NULL,
  brand VARCHAR(128) NULL,
  description TEXT NULL,
  selling_points_json JSON NULL,
  images_json JSON NULL,
  status VARCHAR(32) NOT NULL DEFAULT 'DRAFT',
  current_version_no INT NOT NULL DEFAULT 1,
  compliance_status VARCHAR(16) NULL,
  risk_level VARCHAR(16) NULL,
  created_by CHAR(36) NULL,
  updated_by CHAR(36) NULL,
  version BIGINT NOT NULL DEFAULT 0,
  deleted_at DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_products_store_spu (store_id,spu_code),
  KEY idx_products_store_status (store_id,status),
  KEY idx_products_category (category_id),
  CONSTRAINT chk_products_status CHECK (status IN ('DRAFT','PENDING_REVIEW','APPROVED','PUBLISHING','ONLINE','PUBLISH_FAILED','REJECTED','OFFLINE','DELETED')),
  CONSTRAINT chk_products_version_no CHECK (current_version_no >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='products; display price derived from active SKUs, not stored here';

CREATE TABLE product_skus (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  product_id CHAR(36) NOT NULL,
  sku_code VARCHAR(64) NOT NULL,
  spec_json JSON NULL,
  price_cents BIGINT NOT NULL DEFAULT 0,
  cost_cents BIGINT NOT NULL DEFAULT 0,
  status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE',
  version BIGINT NOT NULL DEFAULT 0,
  deleted_at DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_product_skus_store_code (store_id,sku_code),
  KEY idx_product_skus_product_status (product_id,status),
  CONSTRAINT chk_product_skus_amounts CHECK (price_cents >= 0 AND cost_cents >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='product_skus';

CREATE TABLE product_versions (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  product_id CHAR(36) NOT NULL,
  version_no INT NOT NULL,
  snapshot_json JSON NOT NULL,
  compliance_json JSON NULL,
  operator_id CHAR(36) NULL,
  source VARCHAR(32) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_product_versions_product_ver (product_id,version_no),
  KEY idx_product_versions_store (store_id),
  CONSTRAINT chk_product_versions_ver CHECK (version_no >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='product_versions; immutable snapshot, append only';

CREATE TABLE product_compliance_checks (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  product_id CHAR(36) NOT NULL,
  version_no INT NOT NULL,
  status VARCHAR(16) NOT NULL,
  issues_json JSON NOT NULL,
  checker_version VARCHAR(64) NOT NULL,
  checked_at DATETIME(3) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_compliance_product_ver (product_id,version_no),
  CONSTRAINT chk_compliance_status CHECK (status IN ('PASS','FAIL'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='product_compliance_checks';

-- ============================================================
-- 3.2.3 Inventory & purchase (6)
-- ============================================================
CREATE TABLE inventory (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  sku_id CHAR(36) NOT NULL,
  on_hand BIGINT NOT NULL DEFAULT 0,
  reserved BIGINT NOT NULL DEFAULT 0,
  locked BIGINT NOT NULL DEFAULT 0,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_inventory_sku (sku_id),
  KEY idx_inventory_store (store_id),
  KEY idx_inventory_store_sku (store_id,sku_id),
  CONSTRAINT chk_inventory_nonnegative CHECK (on_hand >= 0 AND reserved >= 0 AND locked >= 0 AND on_hand - reserved - locked >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='inventory; available = on_hand - reserved - locked >= 0';

CREATE TABLE inventory_logs (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  sku_id CHAR(36) NOT NULL,
  change_type VARCHAR(32) NOT NULL,
  delta_on_hand BIGINT NOT NULL,
  delta_reserved BIGINT NOT NULL,
  delta_locked BIGINT NOT NULL,
  before_json JSON NOT NULL,
  after_json JSON NOT NULL,
  biz_type VARCHAR(64) NOT NULL,
  biz_id CHAR(36) NOT NULL,
  operator_id CHAR(36) NULL,
  source VARCHAR(32) NOT NULL,
  trace_id VARCHAR(64) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_inventory_logs_sku_created (sku_id,created_at),
  KEY idx_inventory_logs_biz (biz_type,biz_id),
  KEY idx_inventory_logs_store (store_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='inventory_logs; append-only; each business action writes once';

CREATE TABLE inventory_policies (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  sku_id CHAR(36) NOT NULL,
  safety_stock INT NOT NULL,
  lead_time_days INT NOT NULL,
  safety_cover_days INT NOT NULL,
  near_stockout_days INT NOT NULL,
  slow_moving_days INT NOT NULL,
  slow_moving_min_available INT NOT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_inventory_policies_store_sku (store_id,sku_id),
  CONSTRAINT chk_inventory_policies_nonneg CHECK (safety_stock >= 0 AND lead_time_days >= 0 AND safety_cover_days >= 0 AND near_stockout_days >= 0 AND slow_moving_days >= 0 AND slow_moving_min_available >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='inventory_policies; SKU-level overrides';

CREATE TABLE inventory_alerts (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  sku_id CHAR(36) NOT NULL,
  alert_type VARCHAR(32) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
  severity VARCHAR(16) NOT NULL,
  evidence_json JSON NOT NULL,
  active_key VARCHAR(128) NULL,
  opened_at DATETIME(3) NOT NULL,
  acknowledged_at DATETIME(3) NULL,
  closed_at DATETIME(3) NULL,
  close_reason VARCHAR(255) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_inventory_alerts_active (active_key),
  KEY idx_inventory_alerts_store_sku_status (store_id,sku_id,status),
  CONSTRAINT chk_inventory_alerts_status CHECK (status IN ('OPEN','ACKNOWLEDGED','CLOSED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='inventory_alerts; active_key NULL when closed; unique NULL allowed';

CREATE TABLE purchase_orders (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  sku_id CHAR(36) NOT NULL,
  quantity INT NOT NULL,
  received_quantity INT NOT NULL DEFAULT 0,
  status VARCHAR(32) NOT NULL DEFAULT 'ORDERED',
  approval_id CHAR(36) NOT NULL,
  supplier VARCHAR(128) NULL,
  expected_at DATETIME(3) NULL,
  created_by CHAR(36) NOT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_purchase_orders_approval (approval_id),
  KEY idx_purchase_orders_store_status (store_id,status),
  KEY idx_purchase_orders_sku (sku_id),
  CONSTRAINT chk_purchase_orders_qty CHECK (quantity > 0 AND received_quantity >= 0 AND received_quantity <= quantity),
  CONSTRAINT chk_purchase_orders_status CHECK (status IN ('ORDERED','PARTIALLY_RECEIVED','RECEIVED','CANCELLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='purchase_orders; created only after approval execution';

CREATE TABLE purchase_order_receipts (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  purchase_order_id CHAR(36) NOT NULL,
  quantity INT NOT NULL,
  received_by CHAR(36) NOT NULL,
  received_at DATETIME(3) NOT NULL,
  idempotency_key VARCHAR(128) NOT NULL,
  note VARCHAR(512) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_purchase_receipts_idem (idempotency_key),
  KEY idx_purchase_receipts_po (purchase_order_id),
  CONSTRAINT chk_purchase_receipts_qty CHECK (quantity > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='purchase_order_receipts';

-- ============================================================
-- 3.2.4 Cart, address & orders (6)
-- ============================================================
CREATE TABLE carts (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  user_id CHAR(36) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_carts_user_store (user_id,store_id),
  KEY idx_carts_store (store_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='carts; one cart per user per store';

CREATE TABLE cart_items (
  id CHAR(36) NOT NULL,
  cart_id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  sku_id CHAR(36) NOT NULL,
  quantity INT NOT NULL,
  selected BOOLEAN NOT NULL DEFAULT TRUE,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_cart_items_cart_sku (cart_id,sku_id),
  KEY idx_cart_items_store (store_id),
  CONSTRAINT chk_cart_items_qty CHECK (quantity > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='cart_items';

CREATE TABLE user_addresses (
  id CHAR(36) NOT NULL,
  user_id CHAR(36) NOT NULL,
  recipient VARCHAR(128) NOT NULL,
  phone VARCHAR(32) NOT NULL,
  province VARCHAR(64) NOT NULL,
  city VARCHAR(64) NOT NULL,
  district VARCHAR(64) NULL,
  detail VARCHAR(512) NOT NULL,
  is_default BOOLEAN NOT NULL DEFAULT FALSE,
  deleted_at DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_user_addresses_user (user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='user_addresses; consumer global table, soft delete';

CREATE TABLE orders (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  user_id CHAR(36) NOT NULL,
  order_source VARCHAR(16) NOT NULL DEFAULT 'NORMAL',
  status VARCHAR(32) NOT NULL DEFAULT 'PENDING_PAYMENT',
  risk_level VARCHAR(16) NOT NULL DEFAULT 'NONE',
  total_item_cents BIGINT NOT NULL DEFAULT 0,
  discount_cents BIGINT NOT NULL DEFAULT 0,
  freight_cents BIGINT NOT NULL DEFAULT 0,
  payable_cents BIGINT NOT NULL DEFAULT 0,
  refunded_cents BIGINT NOT NULL DEFAULT 0,
  coupon_id CHAR(36) NULL,
  coupon_discount_cents BIGINT NOT NULL DEFAULT 0,
  shipping_address_json JSON NOT NULL,
  payment_deadline_at DATETIME(3) NOT NULL,
  paid_at DATETIME(3) NULL,
  shipped_at DATETIME(3) NULL,
  delivered_at DATETIME(3) NULL,
  completed_at DATETIME(3) NULL,
  cancelled_at DATETIME(3) NULL,
  cancel_reason VARCHAR(255) NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_orders_user_status (user_id,status),
  KEY idx_orders_store_status (store_id,status),
  KEY idx_orders_deadline_status (payment_deadline_at,status),
  CONSTRAINT chk_orders_source CHECK (order_source IN ('NORMAL','FLASH_SALE')),
  CONSTRAINT chk_orders_status CHECK (status IN ('PENDING_PAYMENT','PAID','SHIPPED','DELIVERED','COMPLETED','CANCELLED')),
  CONSTRAINT chk_orders_risk CHECK (risk_level IN ('NONE','LOW','MEDIUM','HIGH')),
  CONSTRAINT chk_orders_amounts CHECK (total_item_cents >= 0 AND discount_cents >= 0 AND freight_cents >= 0 AND payable_cents >= 0 AND refunded_cents >= 0 AND coupon_discount_cents >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='orders; creation idempotency via idempotency_records(scope,key) + business checks';

CREATE TABLE order_items (
  id CHAR(36) NOT NULL,
  order_id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  product_id CHAR(36) NOT NULL,
  sku_id CHAR(36) NOT NULL,
  title_snapshot VARCHAR(255) NOT NULL,
  spec_snapshot_json JSON NULL,
  unit_price_cents BIGINT NOT NULL,
  quantity INT NOT NULL,
  line_amount_cents BIGINT NOT NULL,
  discount_share_cents BIGINT NOT NULL DEFAULT 0,
  paid_amount_cents BIGINT NOT NULL,
  activity_id CHAR(36) NULL,
  flash_sale_record_id CHAR(36) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_order_items_order (order_id),
  KEY idx_order_items_store (store_id),
  CONSTRAINT chk_order_items_amounts CHECK (unit_price_cents >= 0 AND quantity > 0 AND line_amount_cents >= 0 AND discount_share_cents >= 0 AND paid_amount_cents >= 0 AND paid_amount_cents = line_amount_cents - discount_share_cents)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='order_items; snapshots at order creation';

CREATE TABLE product_reviews (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  order_id CHAR(36) NOT NULL,
  order_item_id CHAR(36) NOT NULL,
  product_id CHAR(36) NOT NULL,
  sku_id CHAR(36) NOT NULL,
  user_id CHAR(36) NOT NULL,
  rating TINYINT NOT NULL,
  content TEXT NULL,
  images_json JSON NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'PUBLISHED',
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_product_reviews_order_item (order_item_id),
  KEY idx_product_reviews_product (product_id,created_at),
  CONSTRAINT chk_product_reviews_rating CHECK (rating BETWEEN 1 AND 5),
  CONSTRAINT chk_product_reviews_status CHECK (status IN ('PUBLISHED','HIDDEN'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='product_reviews; only completed orders; one review per order item';

-- ============================================================
-- 3.2.5 Payment, logistics & aftersales (8)
-- ============================================================
CREATE TABLE payments (
  id CHAR(36) NOT NULL,
  order_id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  user_id CHAR(36) NOT NULL,
  amount_cents BIGINT NOT NULL,
  attempt_no INT NOT NULL DEFAULT 1,
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
  channel VARCHAR(32) NOT NULL,
  external_payment_no VARCHAR(128) NULL,
  callback_id VARCHAR(128) NULL,
  idempotency_key VARCHAR(128) NULL,
  paid_at DATETIME(3) NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_payments_order (order_id),
  UNIQUE KEY uk_payments_callback (callback_id),
  KEY idx_payments_store_user (store_id,user_id),
  KEY idx_payments_status (status),
  CONSTRAINT chk_payments_attempt CHECK (attempt_no >= 1),
  CONSTRAINT chk_payments_amount CHECK (amount_cents >= 0),
  CONSTRAINT chk_payments_status CHECK (status IN ('PENDING','SUCCEEDED','FAILED','TIMEOUT','CANCELLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='payments; one record per order, retry increments attempt_no';

CREATE TABLE refunds (
  id CHAR(36) NOT NULL,
  order_id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  refund_type VARCHAR(32) NOT NULL,
  status VARCHAR(32) NOT NULL DEFAULT 'PENDING_APPROVAL',
  reason_code VARCHAR(32) NOT NULL,
  reason_text VARCHAR(512) NULL,
  amount_cents BIGINT NOT NULL,
  item_refund_cents BIGINT NOT NULL DEFAULT 0,
  freight_refund_cents BIGINT NOT NULL DEFAULT 0,
  approval_id CHAR(36) NOT NULL,
  requester_user_id CHAR(36) NOT NULL,
  idempotency_key VARCHAR(128) NOT NULL,
  payment_refund_no VARCHAR(128) NULL,
  external_refund_no VARCHAR(128) NULL,
  callback_id VARCHAR(128) NULL,
  failure_reason VARCHAR(512) NULL,
  completed_at DATETIME(3) NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_refunds_approval (approval_id),
  UNIQUE KEY uk_refunds_idem (idempotency_key),
  UNIQUE KEY uk_refunds_callback (callback_id),
  KEY idx_refunds_order (order_id),
  KEY idx_refunds_store_status (store_id,status),
  CONSTRAINT chk_refunds_type CHECK (refund_type IN ('REFUND_ONLY','RETURN_REFUND','COMPENSATION')),
  CONSTRAINT chk_refunds_status CHECK (status IN ('PENDING_APPROVAL','APPROVED','AWAITING_RETURN','INSPECTING','REFUNDING','SUCCEEDED','FAILED','REJECTED','CANCELLED')),
  CONSTRAINT chk_refunds_amounts CHECK (amount_cents >= 0 AND item_refund_cents >= 0 AND freight_refund_cents >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='refunds; approval_id unique; status independent from order fulfillment status';

CREATE TABLE refund_items (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  refund_id CHAR(36) NOT NULL,
  order_item_id CHAR(36) NOT NULL,
  quantity INT NOT NULL,
  amount_cents BIGINT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_refund_items_refund_item (refund_id,order_item_id),
  KEY idx_refund_items_order_item (order_item_id),
  CONSTRAINT chk_refund_items_amounts CHECK (quantity > 0 AND amount_cents >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='refund_items; whole order item refund only in v1';

CREATE TABLE return_orders (
  id CHAR(36) NOT NULL,
  refund_id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  order_id CHAR(36) NOT NULL,
  tracking_no VARCHAR(128) NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'CREATED',
  shipped_at DATETIME(3) NULL,
  received_at DATETIME(3) NULL,
  inspection_result VARCHAR(16) NULL,
  inspected_by CHAR(36) NULL,
  inspected_at DATETIME(3) NULL,
  notes TEXT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_return_orders_refund (refund_id),
  KEY idx_return_orders_store (store_id),
  CONSTRAINT chk_return_orders_status CHECK (status IN ('CREATED','IN_TRANSIT','RECEIVED','INSPECTING','PASSED','FAILED','CANCELLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='return_orders';

CREATE TABLE logistics (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  order_id CHAR(36) NOT NULL,
  shipment_type VARCHAR(16) NOT NULL DEFAULT 'ORIGINAL',
  reshipment_id CHAR(36) NULL,
  tracking_no VARCHAR(128) NOT NULL,
  carrier VARCHAR(64) NULL,
  status VARCHAR(32) NOT NULL DEFAULT 'CREATED',
  shipped_at DATETIME(3) NULL,
  delivered_at DATETIME(3) NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_logistics_tracking (tracking_no),
  KEY idx_logistics_order (order_id),
  KEY idx_logistics_store_status (store_id,status),
  CONSTRAINT chk_logistics_type CHECK (shipment_type IN ('ORIGINAL','RESHIP')),
  CONSTRAINT chk_logistics_status CHECK (status IN ('CREATED','PICKED_UP','IN_TRANSIT','OUT_FOR_DELIVERY','DELIVERED','STALLED','EXCEPTION'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='logistics; one original shipment per order; reship uses RESHIP type';

CREATE TABLE logistics_events (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  logistics_id CHAR(36) NOT NULL,
  event_code VARCHAR(32) NOT NULL,
  description VARCHAR(512) NULL,
  event_time DATETIME(3) NOT NULL,
  external_event_id VARCHAR(128) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_logistics_events_ext (external_event_id),
  KEY idx_logistics_events_log_time (logistics_id,event_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='logistics_events; event_time ordering; out-of-order events do not regress status';

CREATE TABLE reshipments (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  order_id CHAR(36) NOT NULL,
  anomaly_id CHAR(36) NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'CREATED',
  approval_id CHAR(36) NOT NULL,
  created_by CHAR(36) NOT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_reshipments_approval (approval_id),
  KEY idx_reshipments_order (order_id),
  KEY idx_reshipments_store (store_id),
  CONSTRAINT chk_reshipments_status CHECK (status IN ('CREATED','SHIPPED','CANCELLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='reshipments; created only after approval execution';

CREATE TABLE reshipment_items (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  reshipment_id CHAR(36) NOT NULL,
  order_item_id CHAR(36) NOT NULL,
  sku_id CHAR(36) NOT NULL,
  quantity INT NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_reshipment_items_reship_item (reshipment_id,order_item_id),
  KEY idx_reshipment_items_sku (sku_id),
  CONSTRAINT chk_reshipment_items_qty CHECK (quantity > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='reshipment_items';

-- ============================================================
-- 3.2.6 Marketing (6)
-- ============================================================
CREATE TABLE flash_sale_activities (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  name VARCHAR(128) NOT NULL,
  status VARCHAR(32) NOT NULL DEFAULT 'DRAFT',
  start_at DATETIME(3) NOT NULL,
  end_at DATETIME(3) NOT NULL,
  approval_id CHAR(36) NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_by CHAR(36) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_flash_activities_store_status_start (store_id,status,start_at),
  CONSTRAINT chk_flash_activities_status CHECK (status IN ('DRAFT','PENDING_REVIEW','APPROVED','REJECTED','SCHEDULED','ACTIVE','PAUSED','ENDED')),
  CONSTRAINT chk_flash_activities_time CHECK (end_at > start_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='flash_sale_activities; SOLD_OUT is derived from items.remaining_stock=0, not persisted status';

CREATE TABLE flash_sale_items (
  id CHAR(36) NOT NULL,
  activity_id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  sku_id CHAR(36) NOT NULL,
  sale_price_cents BIGINT NOT NULL,
  activity_stock INT NOT NULL,
  remaining_stock INT NOT NULL,
  per_user_limit INT NOT NULL,
  allow_coupon BOOLEAN NOT NULL DEFAULT FALSE,
  sold_out_at DATETIME(3) NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_flash_items_activity_sku (activity_id,sku_id),
  KEY idx_flash_items_store_sku (store_id,sku_id),
  CONSTRAINT chk_flash_items_amounts CHECK (sale_price_cents >= 0 AND activity_stock > 0 AND per_user_limit >= 1),
  CONSTRAINT chk_flash_items_stock CHECK (remaining_stock >= 0 AND remaining_stock <= activity_stock)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='flash_sale_items; publish locks activity_stock into inventory.locked';

CREATE TABLE flash_sale_records (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  activity_id CHAR(36) NOT NULL,
  activity_item_id CHAR(36) NOT NULL,
  user_id CHAR(36) NOT NULL,
  quantity INT NOT NULL,
  status VARCHAR(32) NOT NULL DEFAULT 'PENDING_ORDER',
  order_id CHAR(36) NULL,
  idempotency_key VARCHAR(128) NOT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_flash_records_idem (idempotency_key),
  KEY idx_flash_records_item_user_status (activity_item_id,user_id,status),
  KEY idx_flash_records_activity (activity_id),
  KEY idx_flash_records_order (order_id),
  CONSTRAINT chk_flash_records_qty CHECK (quantity > 0),
  CONSTRAINT chk_flash_records_status CHECK (status IN ('PENDING_ORDER','ORDER_CREATED','PAID','FAILED','EXPIRED','CANCELLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='flash_sale_records; purchase limit counts PENDING_ORDER + ORDER_CREATED + PAID';

CREATE TABLE coupons (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  name VARCHAR(128) NOT NULL,
  coupon_type VARCHAR(16) NOT NULL,
  threshold_cents BIGINT NOT NULL DEFAULT 0,
  discount_amount_cents BIGINT NOT NULL DEFAULT 0,
  discount_rate_bps INT NOT NULL DEFAULT 0,
  max_discount_cents BIGINT NULL,
  scope_type VARCHAR(32) NOT NULL,
  scope_ids_json JSON NULL,
  total_quantity INT NOT NULL,
  claimed_quantity INT NOT NULL DEFAULT 0,
  per_user_limit INT NOT NULL,
  claim_start_at DATETIME(3) NOT NULL,
  claim_end_at DATETIME(3) NOT NULL,
  use_start_at DATETIME(3) NOT NULL,
  use_end_at DATETIME(3) NOT NULL,
  status VARCHAR(32) NOT NULL DEFAULT 'DRAFT',
  approval_id CHAR(36) NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_by CHAR(36) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_coupons_store_status (store_id,status),
  CONSTRAINT chk_coupons_type CHECK (coupon_type IN ('AMOUNT_OFF','PERCENT_OFF')),
  CONSTRAINT chk_coupons_scope CHECK (scope_type IN ('ALL_STORE_PRODUCTS','PRODUCT_LIST')),
  CONSTRAINT chk_coupons_status CHECK (status IN ('DRAFT','PENDING_REVIEW','APPROVED','REJECTED','ACTIVE','PAUSED','ENDED')),
  CONSTRAINT chk_coupons_quantity CHECK (total_quantity >= 0 AND claimed_quantity >= 0 AND claimed_quantity <= total_quantity AND per_user_limit >= 1),
  CONSTRAINT chk_coupons_discount CHECK (threshold_cents >= 0 AND discount_amount_cents >= 0 AND discount_rate_bps >= 0 AND (max_discount_cents IS NULL OR max_discount_cents >= 0)),
  CONSTRAINT chk_coupons_window CHECK (claim_end_at >= claim_start_at AND use_end_at >= use_start_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='coupons; total_quantity only increases; claimed_quantity <= total_quantity';

CREATE TABLE user_coupons (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  coupon_id CHAR(36) NOT NULL,
  user_id CHAR(36) NOT NULL,
  claim_no INT NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'UNUSED',
  claimed_at DATETIME(3) NOT NULL,
  locked_order_id CHAR(36) NULL,
  used_order_id CHAR(36) NULL,
  used_at DATETIME(3) NULL,
  expire_at DATETIME(3) NOT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_user_coupons_coupon_user_no (coupon_id,user_id,claim_no),
  KEY idx_user_coupons_user_status (user_id,status),
  KEY idx_user_coupons_store (store_id),
  CONSTRAINT chk_user_coupons_claim_no CHECK (claim_no >= 1),
  CONSTRAINT chk_user_coupons_status CHECK (status IN ('UNUSED','LOCKED','USED','EXPIRED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='user_coupons; per_user_limit counts UNUSED+LOCKED+USED (EXPIRED excluded)';

CREATE TABLE coupon_usages (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  user_coupon_id CHAR(36) NOT NULL,
  order_id CHAR(36) NOT NULL,
  status VARCHAR(16) NOT NULL,
  discount_cents BIGINT NOT NULL DEFAULT 0,
  idempotency_key VARCHAR(128) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_coupon_usages_idem (idempotency_key),
  UNIQUE KEY uk_coupon_usages_user_order (user_coupon_id,order_id),
  KEY idx_coupon_usages_order (order_id),
  CONSTRAINT chk_coupon_usages_status CHECK (status IN ('LOCKED','USED','RELEASED','RETURNED')),
  CONSTRAINT chk_coupon_usages_discount CHECK (discount_cents >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='coupon_usages; one coupon per order';

-- ============================================================
-- 3.2.7 Ads (5)
-- ============================================================
CREATE TABLE ad_campaigns (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  product_id CHAR(36) NOT NULL,
  name VARCHAR(128) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
  budget_cents BIGINT NOT NULL DEFAULT 0,
  target_roas DECIMAL(10,4) NULL,
  start_at DATETIME(3) NOT NULL,
  end_at DATETIME(3) NULL,
  approval_id CHAR(36) NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_ad_campaigns_store_status (store_id,status),
  KEY idx_ad_campaigns_product (product_id),
  CONSTRAINT chk_ad_campaigns_status CHECK (status IN ('DRAFT','ACTIVE','PAUSED','ENDED')),
  CONSTRAINT chk_ad_campaigns_budget CHECK (budget_cents >= 0),
  CONSTRAINT chk_ad_campaigns_roas CHECK (target_roas IS NULL OR target_roas >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='ad_campaigns; target_roas NULL uses store default';

CREATE TABLE ad_metrics_daily (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  campaign_id CHAR(36) NOT NULL,
  stat_date DATE NOT NULL,
  impressions BIGINT NOT NULL DEFAULT 0,
  clicks BIGINT NOT NULL DEFAULT 0,
  spend_cents BIGINT NOT NULL DEFAULT 0,
  conversions BIGINT NOT NULL DEFAULT 0,
  revenue_cents BIGINT NOT NULL DEFAULT 0,
  import_batch_id CHAR(36) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_ad_metrics_campaign_date (campaign_id,stat_date),
  KEY idx_ad_metrics_store_date (store_id,stat_date),
  CONSTRAINT chk_ad_metrics_nonneg CHECK (impressions >= 0 AND clicks >= 0 AND spend_cents >= 0 AND conversions >= 0 AND revenue_cents >= 0),
  CONSTRAINT chk_ad_metrics_clicks CHECK (clicks <= impressions)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='ad_metrics_daily; platform-reported simulated data; stat_date is store business date';

CREATE TABLE ad_anomaly_findings (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  campaign_id CHAR(36) NOT NULL,
  anomaly_type VARCHAR(32) NOT NULL,
  stat_date DATE NOT NULL,
  severity VARCHAR(16) NOT NULL,
  evidence_json JSON NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
  active_key VARCHAR(128) NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_ad_findings_active (active_key),
  KEY idx_ad_findings_store_campaign_status (store_id,campaign_id,status),
  KEY idx_ad_findings_anomaly_type (anomaly_type,stat_date),
  CONSTRAINT chk_ad_findings_status CHECK (status IN ('OPEN','ACKNOWLEDGED','CLOSED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='ad_anomaly_findings; active_key NULL when closed';

CREATE TABLE ad_import_batches (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  file_name VARCHAR(255) NOT NULL,
  file_sha256 CHAR(64) NOT NULL,
  import_mode VARCHAR(32) NOT NULL,
  status VARCHAR(32) NOT NULL,
  total_rows INT NOT NULL DEFAULT 0,
  applied_rows INT NOT NULL DEFAULT 0,
  skipped_rows INT NOT NULL DEFAULT 0,
  error_rows INT NOT NULL DEFAULT 0,
  storage_path VARCHAR(512) NULL,
  created_by CHAR(36) NOT NULL,
  finished_at DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_ad_import_store_sha_mode (store_id,file_sha256,import_mode),
  KEY idx_ad_import_store_status (store_id,status),
  CONSTRAINT chk_ad_import_mode CHECK (import_mode IN ('REJECT_DUPLICATE','OVERWRITE','APPEND_NEW_ONLY')),
  CONSTRAINT chk_ad_import_status CHECK (status IN ('UPLOADED','VALIDATING','READY','CONFIRM_PENDING','APPLIED','REJECTED','FAILED')),
  CONSTRAINT chk_ad_import_counts CHECK (total_rows >= 0 AND applied_rows >= 0 AND skipped_rows >= 0 AND error_rows >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='ad_import_batches; same file+mode returns existing batch';

CREATE TABLE ad_import_errors (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  batch_id CHAR(36) NOT NULL,
  row_no INT NOT NULL,
  error_code VARCHAR(64) NOT NULL,
  message VARCHAR(512) NOT NULL,
  raw_row_json JSON NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_ad_import_errors_batch (batch_id,row_no),
  CONSTRAINT chk_ad_import_errors_row CHECK (row_no >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='ad_import_errors';

-- ============================================================
-- 3.2.8 Support & anomaly (5)
-- ============================================================
CREATE TABLE support_tickets (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  user_id CHAR(36) NOT NULL,
  order_id CHAR(36) NULL,
  intent VARCHAR(32) NULL,
  priority VARCHAR(8) NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'OPEN',
  assignee_id CHAR(36) NULL,
  channel VARCHAR(16) NOT NULL,
  last_agent_run_id CHAR(36) NULL,
  closed_at DATETIME(3) NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_support_tickets_store_status (store_id,status),
  KEY idx_support_tickets_user (user_id,created_at),
  CONSTRAINT chk_support_tickets_status CHECK (status IN ('OPEN','PROCESSING','WAITING_USER','MANUAL','RESOLVED','CLOSED')),
  CONSTRAINT chk_support_tickets_intent CHECK (intent IS NULL OR intent IN ('ORDER_STATUS','LOGISTICS','PRODUCT_INFO','INVENTORY','REFUND_RETURN','MODIFY_ADDRESS','COMPLAINT','URGENT','HUMAN')),
  CONSTRAINT chk_support_tickets_priority CHECK (priority IS NULL OR priority IN ('P1','P2','P3'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='support_tickets';

CREATE TABLE support_messages (
  id CHAR(36) NOT NULL,
  ticket_id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  sender_type VARCHAR(16) NOT NULL,
  sender_id CHAR(36) NULL,
  content TEXT NOT NULL,
  citations_json JSON NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'DRAFT',
  run_id CHAR(36) NULL,
  sent_at DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_support_messages_ticket (ticket_id,created_at),
  CONSTRAINT chk_support_messages_sender CHECK (sender_type IN ('USER','AGENT','STAFF','SYSTEM')),
  CONSTRAINT chk_support_messages_status CHECK (status IN ('DRAFT','SENT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='support_messages; DRAFT -> SENT only after confirmation/human send';

CREATE TABLE notifications (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  user_id CHAR(36) NULL COMMENT 'NULL means store-internal notification',
  audience VARCHAR(16) NOT NULL,
  notification_type VARCHAR(64) NOT NULL,
  title VARCHAR(255) NOT NULL,
  content TEXT NOT NULL,
  payload_json JSON NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'CREATED',
  read_at DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_notifications_store_user_created (store_id,user_id,created_at),
  CONSTRAINT chk_notifications_audience CHECK (audience IN ('USER','STORE_OPS')),
  CONSTRAINT chk_notifications_status CHECK (status IN ('CREATED','SENT','READ','FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='notifications; does not replace business status';

CREATE TABLE anomaly_tickets (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  anomaly_type VARCHAR(32) NOT NULL,
  scope_type VARCHAR(16) NOT NULL,
  scope_id CHAR(36) NOT NULL,
  order_id CHAR(36) NULL,
  risk_level VARCHAR(16) NOT NULL,
  priority VARCHAR(8) NOT NULL,
  status VARCHAR(32) NOT NULL DEFAULT 'OPEN',
  active_key VARCHAR(128) NULL,
  evidence_json JSON NOT NULL,
  plan_json JSON NULL,
  first_detected_at DATETIME(3) NOT NULL,
  last_detected_at DATETIME(3) NOT NULL,
  closed_at DATETIME(3) NULL,
  close_reason VARCHAR(512) NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_anomaly_tickets_active (active_key),
  KEY idx_anomaly_tickets_store_status (store_id,status),
  KEY idx_anomaly_tickets_store_type (store_id,anomaly_type),
  CONSTRAINT chk_anomaly_tickets_scope CHECK (scope_type IN ('ORDER','PRODUCT','STORE')),
  CONSTRAINT chk_anomaly_tickets_risk CHECK (risk_level IN ('HIGH','MEDIUM','LOW')),
  CONSTRAINT chk_anomaly_tickets_priority CHECK (priority IN ('P1','P2','P3')),
  CONSTRAINT chk_anomaly_tickets_status CHECK (status IN ('OPEN','ANALYZING','PENDING_APPROVAL','PENDING_CONFIRMATION','EXECUTING','VERIFYING','CLOSED','REJECTED','FAILED','REPLAN','MANUAL'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='anomaly_tickets; active_key unique while open; scope+type dedup';

CREATE TABLE anomaly_actions (
  id CHAR(36) NOT NULL,
  ticket_id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  action_type VARCHAR(64) NOT NULL,
  params_json JSON NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'REQUESTED',
  approval_id CHAR(36) NULL,
  result_json JSON NULL,
  created_by CHAR(36) NULL,
  executed_at DATETIME(3) NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_anomaly_actions_ticket (ticket_id),
  KEY idx_anomaly_actions_approval (approval_id),
  CONSTRAINT chk_anomaly_actions_status CHECK (status IN ('REQUESTED','WAITING','EXECUTED','FAILED','REJECTED','CANCELLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='anomaly_actions; MANUAL_TAKEOVER is direct action code, not approval';

-- ============================================================
-- 3.2.9 Approval, audit & reliability (8)
-- ============================================================
CREATE TABLE approval_requests (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  approval_mode VARCHAR(16) NOT NULL,
  action_type VARCHAR(64) NOT NULL,
  biz_type VARCHAR(64) NOT NULL,
  biz_id CHAR(36) NULL,
  expected_biz_version BIGINT NULL,
  params_json JSON NOT NULL,
  params_hash CHAR(64) NOT NULL,
  request_key VARCHAR(128) NOT NULL,
  risk_level VARCHAR(16) NOT NULL,
  summary VARCHAR(512) NULL,
  evidence_json JSON NULL,
  requester_user_id CHAR(36) NOT NULL,
  agent_run_id CHAR(36) NULL,
  checkpoint_id CHAR(36) NULL,
  status VARCHAR(32) NOT NULL DEFAULT 'PENDING',
  expires_at DATETIME(3) NOT NULL,
  decided_by CHAR(36) NULL,
  decided_at DATETIME(3) NULL,
  decision_comment VARCHAR(1024) NULL,
  execution_attempts INT NOT NULL DEFAULT 0,
  execution_error_type VARCHAR(64) NULL,
  execution_error_message VARCHAR(1024) NULL,
  execution_result_json JSON NULL,
  executed_at DATETIME(3) NULL,
  consumed_at DATETIME(3) NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_approval_requests_request_key (request_key),
  KEY idx_approval_requests_store_status_expires (store_id,status,expires_at),
  KEY idx_approval_requests_agent_run (agent_run_id),
  CONSTRAINT chk_approval_requests_mode CHECK (approval_mode IN ('APPROVAL','CONFIRMATION')),
  CONSTRAINT chk_approval_requests_status CHECK (status IN ('PENDING','APPROVED','REJECTED','REVISION_REQUESTED','CANCELLED','EXPIRED','EXECUTED','EXECUTION_FAILED')),
  CONSTRAINT chk_approval_requests_consumed CHECK (consumed_at IS NULL OR status = 'EXECUTED'),
  CONSTRAINT chk_approval_requests_attempts CHECK (execution_attempts >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='approval_requests; version per D2; consumed_at only with EXECUTED';

CREATE TABLE approval_events (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  approval_id CHAR(36) NOT NULL,
  event_type VARCHAR(64) NOT NULL,
  actor_id CHAR(36) NULL,
  comment VARCHAR(1024) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_approval_events_approval (approval_id,created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='approval_events; append-only; includes EXECUTION_RETRY_SCHEDULED etc, no Outbox event for retry per D7';

CREATE TABLE audit_logs (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  actor_type VARCHAR(16) NOT NULL,
  actor_id CHAR(36) NULL,
  source VARCHAR(32) NOT NULL,
  biz_type VARCHAR(64) NOT NULL,
  biz_id CHAR(36) NOT NULL,
  action VARCHAR(64) NOT NULL,
  before_json JSON NULL,
  after_json JSON NULL,
  approval_id CHAR(36) NULL,
  run_id CHAR(36) NULL,
  trace_id VARCHAR(64) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  KEY idx_audit_logs_biz (biz_type,biz_id,created_at),
  KEY idx_audit_logs_store_created (store_id,created_at),
  KEY idx_audit_logs_trace (trace_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='audit_logs; append-only; no public update/delete API';

CREATE TABLE idempotency_records (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NULL,
  scope VARCHAR(128) NOT NULL,
  `key` VARCHAR(128) NOT NULL,
  request_hash CHAR(64) NOT NULL,
  status VARCHAR(16) NOT NULL,
  response_status INT NULL,
  response_body_json JSON NULL,
  resource_type VARCHAR(64) NULL,
  resource_id CHAR(36) NULL,
  expires_at DATETIME(3) NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_idem_records_scope_key (scope,`key`),
  KEY idx_idem_records_expires (expires_at),
  CONSTRAINT chk_idem_records_status CHECK (status IN ('IN_PROGRESS','COMPLETED','FAILED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='idempotency_records; scope includes endpoint+principal; default retention 24h';

CREATE TABLE outbox_events (
  id CHAR(36) NOT NULL,
  event_id CHAR(36) NOT NULL,
  event_type VARCHAR(64) NOT NULL,
  store_id CHAR(36) NULL,
  aggregate_type VARCHAR(64) NOT NULL,
  aggregate_id CHAR(36) NOT NULL,
  aggregate_version BIGINT NOT NULL,
  trace_id VARCHAR(64) NULL,
  payload_json JSON NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'PENDING',
  retry_count INT NOT NULL DEFAULT 0,
  next_attempt_at DATETIME(3) NULL,
  last_error VARCHAR(1024) NULL,
  published_at DATETIME(3) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_outbox_events_event_id (event_id),
  KEY idx_outbox_events_status_next (status,next_attempt_at),
  CONSTRAINT chk_outbox_events_status CHECK (status IN ('PENDING','PUBLISHED','FAILED')),
  CONSTRAINT chk_outbox_events_retry CHECK (retry_count >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='outbox_events; at-least-once delivery';

CREATE TABLE processed_events (
  id CHAR(36) NOT NULL,
  event_id CHAR(36) NOT NULL,
  consumer_name VARCHAR(128) NOT NULL,
  processed_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_processed_events_event_consumer (event_id,consumer_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='processed_events; consumer idempotency';

CREATE TABLE store_configs (
  id CHAR(36) NOT NULL,
  store_id CHAR(36) NOT NULL,
  config_type VARCHAR(32) NOT NULL,
  config_json JSON NOT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  updated_by CHAR(36) NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_store_configs_store_type (store_id,config_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='store_configs; config_type includes INVENTORY/ORDER/SUPPORT/AD/REFUND/ANOMALY/APPROVAL/AGENT/PRODUCT_COMPLIANCE/IMPORT/RAG/EVAL/OBSERVABILITY';

CREATE TABLE reset_batches (
  id CHAR(36) NOT NULL,
  batch_id VARCHAR(128) NOT NULL,
  scope VARCHAR(32) NOT NULL,
  store_ids_json JSON NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'STARTED',
  requested_by CHAR(36) NOT NULL,
  phase_a_started_at DATETIME(3) NULL,
  phase_a_finished_at DATETIME(3) NULL,
  phase_b_started_at DATETIME(3) NULL,
  phase_b_finished_at DATETIME(3) NULL,
  error_json JSON NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (id),
  UNIQUE KEY uk_reset_batches_batch (batch_id),
  KEY idx_reset_batches_status (status),
  CONSTRAINT chk_reset_batches_status CHECK (status IN ('STARTED','FAILED','AGENT_PENDING','COMPLETED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='reset_batches; status only written by Java; status != COMPLETED means half reset';

