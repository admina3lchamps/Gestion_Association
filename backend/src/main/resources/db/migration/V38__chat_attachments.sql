-- V38 : messagerie — pièce jointe d'un message (sondage ou message du bureau partagé, lien vers un document),
-- et conversation à deux supprimée de sa propre messagerie.

-- Pièce jointe chiffrée (JSON avant chiffrement : type, identifiant, titre, texte, adresse), ou NULL
ALTER TABLE chat_messages ADD COLUMN attachment TEXT;

-- Conversation retirée de la liste de la personne ; elle réapparaît au prochain message reçu (sans les anciens,
-- masqués par visible_after_id). Les messages que plus aucun participant ne voit sont effacés de la base.
ALTER TABLE chat_members ADD COLUMN hidden BOOLEAN DEFAULT FALSE NOT NULL;
