-- 在 PostgreSQL test 库执行，数据同步只依赖主键。
CREATE TABLE public.ods_orders (
    id BIGINT NOT NULL,
    order_no VARCHAR(32) NOT NULL,
    customer_id BIGINT NOT NULL,
    product_name VARCHAR(80) NOT NULL,
    amount NUMERIC(12,2) NOT NULL,
    order_status VARCHAR(20) NOT NULL,
    ordered_at TIMESTAMP NOT NULL,
    added_by INTEGER NOT NULL DEFAULT 0,
    added_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_modified_by INTEGER NOT NULL DEFAULT 0,
    last_modified_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    valid INTEGER NOT NULL DEFAULT 1,
    PRIMARY KEY (id)
);

CREATE TABLE public.dwd_orders (
    id BIGINT NOT NULL,
    order_code VARCHAR(32) NOT NULL,
    buyer_id BIGINT NOT NULL,
    product VARCHAR(80) NOT NULL,
    paid_amount NUMERIC(12,2) NOT NULL,
    status_name VARCHAR(20) NOT NULL,
    order_time TIMESTAMP NOT NULL,
    added_by INTEGER NOT NULL DEFAULT 0,
    added_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_modified_by INTEGER NOT NULL DEFAULT 0,
    last_modified_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    valid INTEGER NOT NULL DEFAULT 1,
    PRIMARY KEY (id)
);

CREATE TABLE public.dim_customers (
    id BIGINT NOT NULL,
    display_name VARCHAR(50) NOT NULL,
    city VARCHAR(30) NOT NULL,
    member_level VARCHAR(20) NOT NULL,
    remark VARCHAR(100),
    added_by INTEGER NOT NULL DEFAULT 0,
    added_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_modified_by INTEGER NOT NULL DEFAULT 0,
    last_modified_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    valid INTEGER NOT NULL DEFAULT 1,
    PRIMARY KEY (id)
);

COMMENT ON TABLE public.ods_orders IS '订单增量落地';
COMMENT ON TABLE public.dwd_orders IS '订单明细';
COMMENT ON COLUMN public.dwd_orders.paid_amount IS '订单金额';
COMMENT ON TABLE public.dim_customers IS '客户维度';
