-- V28 : catégories de stock revues (ex. Boissons, Vaisselle, Appareils de cuisine) : valeur par défaut et
-- reclassement des articles de départ (V24) encore dans leur catégorie d'origine.

ALTER TABLE stock_items ALTER COLUMN category SET DEFAULT 'Autre';

UPDATE stock_items SET category = 'Vaisselle', subcategory = 'Gobelets réutilisables'
WHERE name = 'Gobelets réutilisables (Écocups)' AND category = 'Vaisselle & consommables';
UPDATE stock_items SET category = 'Jetable & emballages', subcategory = 'Serviettes en papier'
WHERE name = 'Serviettes en papier' AND category = 'Vaisselle & consommables';
UPDATE stock_items SET category = 'Appareils de cuisine', subcategory = 'Crêpières'
WHERE name = 'Crêpière électrique' AND category = 'Matériel';
UPDATE stock_items SET subcategory = 'Loto & tombola'
WHERE name = 'Cartons de loto' AND category = 'Animation & jeux';
UPDATE stock_items SET category = 'Boissons' WHERE category = 'Buvette';
