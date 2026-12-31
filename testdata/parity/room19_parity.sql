-- Shared parity fixture: the same logical rows Android and iOS must summarize.
-- Dates are Asia/Makassar (UTC+8); the window is the whole of 2026-12-19,
-- [1797609600000, 1797696000000). Order 4 is 1 ms before the window, order 5
-- starts exactly at its end, and orders 6 / purchase 3 sit on the day before.
PRAGMA user_version = 19;

INSERT INTO store_settings (id, name, phone, tiktok, show_phone, show_tiktok,
    time_zone, logo, show_logo, updated_at, updated_by)
    VALUES (1, 'Cemilin Pempek', '0812', '', 1, 0, 'Asia/Makassar', NULL, 1,
    1797613200000, 'android-a');

INSERT INTO orders (id, uid, customer_name, customer_phone, date_text, mode,
    payment_method, instructions, discount_percent, shipping_idr, tax_percent,
    custom_charge_amount, custom_charge_desc, grand_total, created_at,
    updated_at, updated_by) VALUES
    (1, 'o-1', ' Ani ', '', '19/12/2026', 'Dine-in', 'Tunai', '',
     '0', '0', '0', '0', '', 15000, 1797613200000, 1797613200000, 'android-a'),
    (2, 'o-2', '', '', '19/12/2026', 'Dine-in', 'QRIS', '',
     '0', '0', '0', '0', '', 30000, 1797616800000, 1797616800000, 'android-a'),
    (3, 'o-3', 'Budi', '', '19/12/2026', 'Dine-in', 'Tunai', '',
     '0', '0', '0', '0', '', 20000, 1797627600000, 1797627600000, 'android-a'),
    (4, 'o-before', 'Lama', '', '18/12/2026', 'Dine-in', 'Tunai', '',
     '0', '0', '0', '0', '', 999000, 1797609599999, 1797609599999, 'android-a'),
    (5, 'o-after', 'Besok', '', '20/12/2026', 'Dine-in', 'Tunai', '',
     '0', '0', '0', '0', '', 111000, 1797696000000, 1797696000000, 'android-a'),
    (6, 'o-yesterday', 'Kemarin', '', '18/12/2026', 'Dine-in', 'Tunai', '',
     '0', '0', '0', '0', '', 222000, 1797523200000, 1797523200000, 'android-a');

INSERT INTO order_items (id, order_id, product_id, name, subtitle, price, qty,
    badge_label, position) VALUES
    (1, 1, 'pempek', 'Pempek bulat', NULL, 5000, 2, 'PB', 0),
    (2, 1, 'es-teh', 'Es teh', NULL, 4000, 1, 'ET', 1),
    (3, 2, 'pempek', 'Pempek bulat', NULL, 6000, 3, 'PB', 0),
    (4, 3, 'pempek', 'Pempek bulat', NULL, 7000, 1, 'PB', 0),
    (5, 3, 'sembunyi', 'Rahasia', NULL, 9000, 2, 'XX', 1),
    (6, 4, 'pempek', 'Pempek bulat', NULL, 1000, 1, 'PB', 0),
    (7, 5, 'pempek', 'Pempek bulat', NULL, 1000, 1, 'PB', 0),
    (8, 6, 'pempek', 'Pempek bulat', NULL, 1000, 1, 'PB', 0);

INSERT INTO purchases (id, uid, supplier_name, supplier_key, purchased_at,
    items_total, shipping_idr, discount_idr, total_idr, paid_idr, note,
    created_at, updated_at, updated_by) VALUES
    (1, 'pu-1', 'Toko A', 'toko a', 1797613200000, 50000, 0, 0, 50000, 20000,
     '', 1797613200000, 1797613200000, 'android-a'),
    (2, 'pu-2', 'Toko B', 'toko b', 1797627600000, 30000, 0, 0, 30000, 30000,
     '', 1797627600000, 1797627600000, 'android-a'),
    (3, 'pu-3', 'Toko C', 'toko c', 1797523200000, 3000, 0, 0, 3000, 0,
     '', 1797523200000, 1797523200000, 'android-a');

INSERT INTO purchase_items (id, purchase_id, product_id, name, unit,
    qty_milli, unit_price, subtotal, position) VALUES
    (1, 1, 'pempek', 'Pempek bulat', 'kg', 2000, 25000, 50000, 0),
    (2, 2, 'pempek', 'Pempek bulat', 'pcs', 2000, 15000, 30000, 0),
    (3, 3, 'pempek', 'Pempek bulat', 'pcs', 1000, 3000, 3000, 0);
