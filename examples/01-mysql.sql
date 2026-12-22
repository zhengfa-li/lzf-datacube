-- 仅在空白的 MySQL test 库执行一次。
USE test;
CREATE TABLE shop_customers (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '客户编号',
    display_name VARCHAR(50) NOT NULL COMMENT '模拟客户名',
    city VARCHAR(30) NOT NULL COMMENT '城市',
    member_level VARCHAR(20) NOT NULL COMMENT '会员等级',
    remark VARCHAR(100) NULL COMMENT '备注',
    added_by INT NOT NULL DEFAULT 0 COMMENT '创建人',
    added_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    last_modified_by INT NOT NULL DEFAULT 0 COMMENT '修改人',
    last_modified_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    valid INT NOT NULL DEFAULT 1 COMMENT '有效标志',
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模拟客户';

CREATE TABLE shop_orders (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '订单编号',
    order_no VARCHAR(32) NOT NULL COMMENT '订单号',
    customer_id BIGINT NOT NULL COMMENT '客户编号',
    product_name VARCHAR(80) NOT NULL COMMENT '商品名称',
    amount DECIMAL(12,2) NOT NULL COMMENT '金额',
    order_status VARCHAR(20) NOT NULL COMMENT '状态',
    ordered_at DATETIME NOT NULL COMMENT '下单时间',
    added_by INT NOT NULL DEFAULT 0 COMMENT '创建人',
    added_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    last_modified_by INT NOT NULL DEFAULT 0 COMMENT '修改人',
    last_modified_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '修改时间',
    valid INT NOT NULL DEFAULT 1 COMMENT '有效标志',
    PRIMARY KEY (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='模拟订单';

CREATE TABLE ods_customer_copy LIKE shop_customers;

INSERT INTO shop_customers (id, display_name, city, member_level, remark, valid) VALUES
(1, '模拟客户甲', '上海', '金卡', NULL, 1),
(2, '模拟客户乙', '杭州', '普通', '门店', 1),
(3, '模拟客户丙', '苏州', '银卡', NULL, 1),
(4, '模拟客户丁', '北京', '金卡', '电商', 1),
(5, '模拟客户戊', '成都', '普通', NULL, 1),
(6, '模拟客户己', '武汉', '银卡', '小程序', 1),
(7, '已注销样本', '广州', '普通', NULL, 0);

INSERT INTO shop_orders (id, order_no, customer_id, product_name, amount, order_status, ordered_at, valid) VALUES
(1, 'DX2026120001', 1, '阅读灯', 89.90, '待发货', '2026-12-01 09:15:00', 1),
(2, 'DX2026120002', 2, '键盘', 129.00, '已完成', '2026-12-02 10:15:00', 1),
(3, 'DX2026120003', 3, '旅行杯', 79.50, '已退款', '2026-12-02 11:15:00', 1),
(4, 'DX2026120004', 4, '鼠标', 249.00, '已支付', '2026-12-03 12:15:00', 1),
(5, 'DX2026120005', 5, '笔记本', 1200.00, '待发货', '2026-12-03 13:15:00', 0),
(6, 'DX2026120006', 6, '收纳盒', 32.80, '已完成', '2026-12-04 14:15:00', 1),
(7, 'DX2026120007', 1, '阅读灯', 16.90, '已退款', '2026-12-04 15:15:00', 1),
(8, 'DX2026120008', 2, '键盘', 380.00, '已支付', '2026-12-05 16:15:00', 1),
(9, 'DX2026120009', 3, '旅行杯', 128.20, '待发货', '2026-12-05 17:15:00', 1),
(10, 'DX2026120010', 4, '鼠标', 19.00, '已完成', '2026-12-06 18:15:00', 1),
(11, 'DX2026120011', 5, '笔记本', 459.90, '已退款', '2026-12-06 19:15:00', 1),
(12, 'DX2026120012', 6, '收纳盒', 1.00, '已支付', '2026-12-07 20:15:00', 0);
