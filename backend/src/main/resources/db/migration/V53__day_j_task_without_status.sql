-- V53 : la tâche « Jour J » n'a ni statut ni responsable : elle est « Fait » et collective (« All »), donc hors des
-- compteurs, des retards et des rappels. La migration ne change que des valeurs : la version précédente de
-- l'application continue de fonctionner sur la base migrée.

UPDATE planning_tasks SET status = 'Fait', responsible = 'All' WHERE dayjtask = TRUE;
