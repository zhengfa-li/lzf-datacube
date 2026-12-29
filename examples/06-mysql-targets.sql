-- MySQL-only equivalents of the PostgreSQL targets for the test project.
USE test;
CREATE TABLE dim_customers LIKE shop_customers;
CREATE TABLE ods_orders LIKE shop_orders;
CREATE TABLE dwd_orders LIKE shop_orders;
ALTER TABLE dwd_orders
    RENAME COLUMN order_no TO order_code,
    RENAME COLUMN customer_id TO buyer_id,
    RENAME COLUMN product_name TO product,
    RENAME COLUMN amount TO paid_amount,
    RENAME COLUMN order_status TO status_name,
    RENAME COLUMN ordered_at TO order_time;

CREATE TABLE dws_customer_orders (
    id BIGINT NOT NULL PRIMARY KEY,
    customer_name VARCHAR(50) NOT NULL,
    city VARCHAR(30) NOT NULL,
    order_count BIGINT NOT NULL,
    total_amount DECIMAL(18,2) NOT NULL,
    added_by INT NOT NULL,
    added_time TIMESTAMP NOT NULL,
    last_modified_by INT NOT NULL,
    last_modified_time TIMESTAMP NOT NULL,
    valid INT NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
