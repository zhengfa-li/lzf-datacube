-- 在 PostgreSQL test 库执行一次。给目标连接账号授予此表的 SELECT、INSERT、UPDATE。
CREATE TABLE public.dws_customer_orders (
    id BIGINT NOT NULL,
    customer_name VARCHAR(50) NOT NULL,
    city VARCHAR(30) NOT NULL,
    order_count BIGINT NOT NULL,
    total_amount NUMERIC(18,2) NOT NULL,
    added_by INTEGER NOT NULL DEFAULT 0,
    added_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_modified_by INTEGER NOT NULL DEFAULT 0,
    last_modified_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    valid INTEGER NOT NULL DEFAULT 1,
    PRIMARY KEY (id)
);

COMMENT ON TABLE public.dws_customer_orders IS '客户订单汇总';
