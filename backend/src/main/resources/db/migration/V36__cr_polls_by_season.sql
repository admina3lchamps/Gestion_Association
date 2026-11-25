-- V36 : comptes rendus et sondages rattachés à une saison. La préparation de la saison suivante ne supprime rien :
-- la nouvelle saison démarre sans compte rendu ni sondage, ceux des saisons précédentes restent consultables en
-- choisissant la saison. Sans saison (NULL, ex. import d'une ancienne sauvegarde) : saison en cours.
ALTER TABLE cr_links ADD COLUMN season_id BIGINT REFERENCES seasons (id);
ALTER TABLE polls ADD COLUMN season_id BIGINT REFERENCES seasons (id);
CREATE INDEX idx_cr_links_season ON cr_links (season_id);
CREATE INDEX idx_polls_season ON polls (season_id);

-- Existant : saison (août → juillet) de la date de réunion, sinon de la date d'ajout
UPDATE cr_links SET season_id = (
    SELECT s.id FROM seasons s
    WHERE s.start_year = EXTRACT(YEAR FROM COALESCE(cr_links.meeting_date, CAST(cr_links.created_at AS DATE)))
        - CASE WHEN EXTRACT(MONTH FROM COALESCE(cr_links.meeting_date, CAST(cr_links.created_at AS DATE))) >= 8 THEN 0 ELSE 1 END);
UPDATE polls SET season_id = (
    SELECT s.id FROM seasons s
    WHERE s.start_year = EXTRACT(YEAR FROM CAST(polls.created_at AS DATE))
        - CASE WHEN EXTRACT(MONTH FROM CAST(polls.created_at AS DATE)) >= 8 THEN 0 ELSE 1 END);
