-- V42 : galerie photos — favoris personnels (une ligne par membre et par photo). Nouvelle table uniquement : la version
-- précédente de l'application l'ignore.
CREATE TABLE photo_favorites (
    photo_id BIGINT NOT NULL REFERENCES photos (id) ON DELETE CASCADE,
    username VARCHAR(255) NOT NULL,
    created_at TIMESTAMP NOT NULL,
    CONSTRAINT pk_photo_favorites PRIMARY KEY (photo_id, username)
);

CREATE INDEX idx_photo_favorites_user ON photo_favorites (username);
