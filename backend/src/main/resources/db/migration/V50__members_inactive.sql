-- Membre désactivé : il a quitté l'association ou changé de rôle. Il garde tout ce dont il a la charge (tâches,
-- événements, « À faire ») et ses présences, mais n'est plus proposé comme responsable, ne compte plus dans les
-- présences et n'est pas recopié dans la saison suivante (Administration › Comptes, « Membres »).
-- Ajout seul, avec valeur par défaut : la version précédente de l'application l'ignore et voit le membre actif.
ALTER TABLE members ADD COLUMN inactive BOOLEAN DEFAULT FALSE NOT NULL;
