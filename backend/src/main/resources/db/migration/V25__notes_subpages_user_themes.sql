-- V25 : sous-pages et texte enrichi dans Notes, préférences de thème Ordinateur / Smartphone par utilisateur.

ALTER TABLE note_pages ADD COLUMN parent_page_id BIGINT;
CREATE INDEX idx_note_pages_parent_id ON note_pages (parent_page_id);
ALTER TABLE note_pages ALTER COLUMN body SET DATA TYPE VARCHAR(200000);

ALTER TABLE app_users ADD COLUMN desktop_appearance VARCHAR(2000);
ALTER TABLE app_users ADD COLUMN mobile_appearance VARCHAR(2000);
