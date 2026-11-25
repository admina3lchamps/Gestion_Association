-- V44 : identité de l'association réglable par les administrateurs (Paramètres › Apparence) — logo choisi.
-- Nouvelle table uniquement : la version précédente de l'application l'ignore (retour arrière sans effet).
-- Les textes (nom, sigle, nom de l'application, année de création, texte d'accueil) sont dans app_settings (clés org_…).

-- Une seule ligne (id = 1) quand un logo a été choisi ; aucune ligne = logo d'origine de l'application.
CREATE TABLE org_logo (
    id INT PRIMARY KEY,
    -- Numéro du logo (organization.logoVersion, paramètre « v » des adresses d'images) : change à chaque logo choisi
    version BIGINT NOT NULL,
    -- Image PNG produite par le serveur (jamais les octets reçus), en base64, comme les autres images gardées en base
    content TEXT NOT NULL,
    width INT NOT NULL,
    height INT NOT NULL,
    updated_at TIMESTAMP NOT NULL,
    -- Compte de l'administrateur qui a choisi ce logo
    updated_by VARCHAR(255),
    CONSTRAINT ck_org_logo_single CHECK (id = 1)
);
