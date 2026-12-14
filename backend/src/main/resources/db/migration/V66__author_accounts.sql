-- Compte de l'auteur d'un compte rendu, d'un message du bureau et d'un élément « À faire » (issue #29) : son image de
-- profil se retrouve par ce compte (AvatarController.keyOf), jamais par le nom affiché, qui reste dans created_by.
-- Colonnes facultatives, sans remplissage ici : chaque création les renseigne désormais, et les lignes déjà écrites
-- reçoivent le compte au démarrage seulement quand l'Historique le donne sans aucun doute
-- (history.AuthorAccountConversion) ; sinon elles gardent les initiales. La version précédente de l'application
-- ignore ces colonnes.
ALTER TABLE cr_links ADD COLUMN created_by_username VARCHAR(255);
ALTER TABLE user_messages ADD COLUMN created_by_username VARCHAR(255);
ALTER TABLE todo_items ADD COLUMN created_by_username VARCHAR(255);
