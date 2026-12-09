-- V54 : droit de modifier la comptabilité. Le bureau la consulte ; seuls les administrateurs et les comptes que
-- l'administrateur désigne (Administration › Bureau) la modifient. Absent ou FALSE : consultation seule. La
-- migration ne fait qu'ajouter une colonne à valeur par défaut : la version précédente de l'application l'ignore.

ALTER TABLE app_users ADD COLUMN accounting_editor BOOLEAN DEFAULT FALSE NOT NULL;
