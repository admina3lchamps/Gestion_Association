-- V63 : identifiant de personne et poste au bureau portés par les membres.
--
-- Un membre est une ligne de members par saison. members.person_id relie les lignes d'une même personne d'une saison
-- à l'autre, et user_member_links.person_id relie un compte à cette personne par son identifiant, et non plus par son
-- nom. L'identité effective d'un membre est COALESCE(person_id, id) (asso.gestion.member.MemberIdentity) : aucune
-- ligne existante n'est récrite ici, une ligne d'avant cette migration a pour identité son propre identifiant.
-- L'application pose person_id = id à chaque nouveau membre, et recopie l'identité effective à la préparation de la
-- saison suivante.
--
-- Le poste au bureau (members.bureau, members.bureau_function) est porté par le membre de la saison et recopié avec
-- lui à la saison suivante.
--
-- Migration qui ne fait qu'ajouter (colonnes facultatives ou avec valeur par défaut, index) : la version précédente de
-- l'application continue de fonctionner sur cette base (elle ignore ces colonnes ; user_member_links.member_name reste
-- écrit).

-- Personne qu'est ce membre ; absente (ligne d'avant V63) : la personne est désignée par members.id.
ALTER TABLE members ADD COLUMN person_id BIGINT;

-- Membre du bureau de la saison, et sa fonction (« Présidente », « Trésorier »…), facultative.
ALTER TABLE members ADD COLUMN bureau BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE members ADD COLUMN bureau_function VARCHAR(100);

-- Personne à laquelle le compte est relié ; absente : lien d'avant V63, encore désigné par member_name seul.
ALTER TABLE user_member_links ADD COLUMN person_id BIGINT;

-- Retrouver les lignes d'une personne (toutes saisons) sans parcourir la table.
CREATE INDEX idx_members_person_id ON members (person_id);
