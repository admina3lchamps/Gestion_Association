-- V26 : sous-catégories des articles de stock (ex. Boissons › Boissons alcoolisées, Vaisselle › Verres).

ALTER TABLE stock_items ADD COLUMN subcategory VARCHAR(80) DEFAULT '' NOT NULL;
