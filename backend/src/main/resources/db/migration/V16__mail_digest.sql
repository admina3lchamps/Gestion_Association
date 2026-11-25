-- Mail récapitulatif : adresse externe (hors tenant Microsoft 365) et fréquence choisie par chaque utilisateur.
-- external_email_source : 'entra' (autres adresses du compte Microsoft 365), 'user' (saisie par l'utilisateur)
-- ou 'admin' (saisie par un administrateur) ; une adresse saisie n'est plus remplacée par celle d'Entra ID.
ALTER TABLE app_users ADD COLUMN external_email VARCHAR(320);
ALTER TABLE app_users ADD COLUMN external_email_source VARCHAR(20);
-- NEVER, DAILY, WEEKLY ou MONTHLY
ALTER TABLE app_users ADD COLUMN mail_frequency VARCHAR(10) DEFAULT 'NEVER' NOT NULL;
-- Dernier récapitulatif traité (les commentaires « nouveaux » sont ceux ajoutés depuis)
ALTER TABLE app_users ADD COLUMN last_digest_at TIMESTAMP;
