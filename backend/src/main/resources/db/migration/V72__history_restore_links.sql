-- Une restauration peut annuler plusieurs actions. Conserver les liens qu'elle a réellement
-- changés pour les remettre en place si le groupe est lui-même annulé.
CREATE TABLE change_restore_links (
    group_id BIGINT NOT NULL REFERENCES change_log(id) ON DELETE CASCADE,
    source_id BIGINT NOT NULL REFERENCES change_log(id) ON DELETE CASCADE,
    reopened BOOLEAN NOT NULL,
    PRIMARY KEY (group_id, source_id)
);
CREATE INDEX idx_change_restore_source ON change_restore_links(source_id);
