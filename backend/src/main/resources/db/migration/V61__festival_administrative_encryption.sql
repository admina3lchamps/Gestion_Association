-- Les contacts et le contenu des fiches s'écrivent dans les colonnes chiffrées.
ALTER TABLE festival_admin_entries ADD COLUMN contact_enc TEXT;
ALTER TABLE festival_admin_entries ADD COLUMN notes_enc TEXT;
