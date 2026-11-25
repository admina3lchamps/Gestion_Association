-- Comptes Microsoft 365 ayant ouvert l'application (choix dans « Paramètres › Comptes et membres »)
CREATE TABLE app_users (
    username VARCHAR(255) PRIMARY KEY,
    display_name VARCHAR(255),
    last_seen TIMESTAMP
);

-- Lien compte ↔ membre confirmé par un administrateur : l'utilisateur n'a plus à indiquer qui il est
ALTER TABLE user_member_links ADD COLUMN admin_confirmed BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE user_member_links ADD COLUMN confirmed_by VARCHAR(255);
