-- Mots de passe « Administratif » chiffrés par l'application (AES-256-GCM, préfixe enc:v1:) : valeur plus longue
ALTER TABLE admin_accounts ALTER COLUMN password SET DATA TYPE VARCHAR(2000);
