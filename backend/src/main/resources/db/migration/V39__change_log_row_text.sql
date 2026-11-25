-- V39 : Historique — état d'une ligne avant / après une modification (JSON) sans limite de colonne. Une page de Notes peut
-- dépasser 20 000 caractères (jusqu'à 3 000 000 avec des photos, V35) : son enregistrement dans l'Historique était refusé,
-- et la page avec lui.
ALTER TABLE change_log_row ALTER COLUMN before_json SET DATA TYPE TEXT;
ALTER TABLE change_log_row ALTER COLUMN after_json SET DATA TYPE TEXT;
