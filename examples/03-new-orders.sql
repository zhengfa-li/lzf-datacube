-- 在首次增量任务成功后执行，只有两条有效订单。
USE test;
INSERT INTO shop_orders (id, order_no, customer_id, product_name, amount, order_status, ordered_at, valid) VALUES
(13, 'DX2026120013', 1, '阅读灯', 66.60, '待发货', '2026-12-07 21:15:00', 1),
(14, 'DX2026120014', 2, '键盘', 155.80, '已完成', '2026-12-08 22:15:00', 1),
(15, 'DX2026120015', 3, '旅行杯', 0.01, '已退款', '2026-12-08 23:15:00', 0);
UPDATE shop_customers SET remark='会员复购' WHERE id=2 AND valid=1;
