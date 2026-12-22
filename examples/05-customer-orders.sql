SELECT c.id, c.display_name AS customer_name, c.city,
       COUNT(o.id) AS order_count, COALESCE(SUM(o.amount), 0) AS total_amount,
       c.added_by, c.added_time, c.last_modified_by, c.last_modified_time, c.valid
FROM shop_customers c
LEFT JOIN shop_orders o ON c.id = o.customer_id
GROUP BY c.id, c.display_name, c.city, c.added_by, c.added_time,
         c.last_modified_by, c.last_modified_time, c.valid;
