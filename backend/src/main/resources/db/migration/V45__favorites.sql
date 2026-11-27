-- V45 : favoris personnels (étoile) — une ligne par compte et par élément mis en favori. « kind » dit de quel type
-- d'élément il s'agit (task, event, todo, admin, note, minutes, stock, poll) et « item_id » est son identifiant dans la
-- table de ce type : pas de clé étrangère (huit tables possibles), la lecture ne rend que les éléments qui existent
-- encore (favorite/FavoriteService). Nouvelle table uniquement : la version précédente de l'application l'ignore.
CREATE TABLE favorites (
    username VARCHAR(255) NOT NULL,
    kind VARCHAR(20) NOT NULL,
    item_id BIGINT NOT NULL,
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT pk_favorites PRIMARY KEY (username, kind, item_id)
);
