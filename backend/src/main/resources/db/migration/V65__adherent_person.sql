-- V65 : un adhérent relié à un membre de l'association par l'identité de sa personne, jamais par son nom.
--
-- adherents.person_id désigne la personne d'un membre (identité effective COALESCE(members.person_id, members.id),
-- asso.gestion.member.MemberIdentity). Le lien est posé par le bureau dans la fiche de l'adhérent ; il donne à la
-- pastille de l'adhérent l'image du compte relié à cette personne par un administrateur. Aucun lien n'est posé ici :
-- ni par le nom, ni par l'adresse e-mail. La préparation de la saison suivante recopie le lien.
--
-- Migration qui ne fait qu'ajouter (colonne facultative, index) : la version précédente de l'application continue
-- de fonctionner sur cette base (elle ignore la colonne).

-- Personne du membre de l'association qu'est cet adhérent ; absente : aucun lien.
ALTER TABLE adherents ADD COLUMN person_id BIGINT;

-- Retrouver l'adhérent d'une personne dans une saison (une personne n'est reliée qu'à un adhérent par saison).
CREATE INDEX idx_adherents_season_person ON adherents (season_id, person_id);
