-- Commentaire libre sur chaque tâche (jusqu'à 4000 caractères), signalé par un triangle rouge dans le planning
ALTER TABLE planning_tasks ADD COLUMN comment VARCHAR(4000);
