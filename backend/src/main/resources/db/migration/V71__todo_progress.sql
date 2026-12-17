-- « À faire » : distinguer le travail commencé parmi les éléments non terminés.
-- La colonne done reste prioritaire : même les versions qui ignorent in_progress
-- continuent à lire, créer et terminer les éléments sans modifier leur structure.
ALTER TABLE todo_items ADD COLUMN in_progress BOOLEAN DEFAULT FALSE NOT NULL;
