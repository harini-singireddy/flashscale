INSERT INTO products (id, name, price, stock)
VALUES (1, 'Flash Phone X', 499.99, 100)
ON CONFLICT (id) DO NOTHING;

INSERT INTO products (id, name, price, stock)
VALUES (2, 'Flash Earbuds', 79.99, 500)
ON CONFLICT (id) DO NOTHING;
