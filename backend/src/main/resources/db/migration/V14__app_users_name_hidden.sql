-- Paramètres › Comptes et membres : nom d'affichage choisi par un administrateur (prioritaire sur le nom Microsoft 365)
-- et comptes retirés de la liste (de retour s'ils ouvrent de nouveau l'application).
ALTER TABLE app_users ADD COLUMN custom_name VARCHAR(255);
ALTER TABLE app_users ADD COLUMN hidden BOOLEAN DEFAULT FALSE NOT NULL;
