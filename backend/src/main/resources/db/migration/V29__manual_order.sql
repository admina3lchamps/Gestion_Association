-- V29 : ordre choisi par glisser-déposer dans « À faire » et « Stocks » (NULL : ordre automatique).

ALTER TABLE todo_items ADD COLUMN display_order INT;
ALTER TABLE stock_items ADD COLUMN display_order INT;
