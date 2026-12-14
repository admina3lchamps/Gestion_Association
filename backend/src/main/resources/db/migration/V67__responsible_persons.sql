-- V67 : un responsable désigné par l'identité de la personne du membre choisi, et plus seulement par son nom.
--
-- Responsable d'une tâche, responsable global d'un événement, responsable d'un « À faire », référent (administrateur)
-- d'une entrée de l'Administratif et d'une fiche administrative de la fête : l'application enregistre désormais, avec le
-- nom, l'identité de la personne du membre choisi dans la liste (identité effective COALESCE(members.person_id,
-- members.id), asso.gestion.member.MemberIdentity). C'est elle qui donne à la pastille l'image du compte relié à cette
-- personne ; le nom reste écrit comme avant (logique qui s'en sert encore, version précédente de l'application).
-- Absente : aucun responsable (« À définir »), ou nom seul (initiales).
--
-- Aucune ligne n'est écrite ici : la conversion unique des responsables déjà enregistrés (nom exact d'un unique
-- membre de la même saison) est faite par l'application au démarrage (asso.gestion.member.ResponsiblePersonConversion).
--
-- Migration qui ne fait qu'ajouter (colonnes facultatives) : la version précédente de l'application continue de
-- fonctionner sur cette base (elle ignore ces colonnes et écrit toujours le nom).

-- Personne du responsable d'une tâche (planning_tasks.responsible)
ALTER TABLE planning_tasks ADD COLUMN responsible_person_id BIGINT;

-- Personne du responsable global d'un événement (association_events.global_responsible)
ALTER TABLE association_events ADD COLUMN global_responsible_person_id BIGINT;

-- Personne du responsable d'un « À faire » (todo_items.responsible)
ALTER TABLE todo_items ADD COLUMN responsible_person_id BIGINT;

-- Personne du référent d'une entrée de l'Administratif (admin_accounts.administrator)
ALTER TABLE admin_accounts ADD COLUMN administrator_person_id BIGINT;

-- Personne du référent d'une fiche administrative de la fête (festival_admin_entries.administrator)
ALTER TABLE festival_admin_entries ADD COLUMN administrator_person_id BIGINT;
