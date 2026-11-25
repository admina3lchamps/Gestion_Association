-- V35 : Notes — photos insérées dans une page (image réduite, incluse dans le texte de la page) : texte sans limite de colonne
-- (la taille maximale reste vérifiée par NotesService).
ALTER TABLE note_pages ALTER COLUMN body SET DATA TYPE TEXT;
