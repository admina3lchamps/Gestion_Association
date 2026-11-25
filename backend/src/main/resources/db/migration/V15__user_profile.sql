-- Menu « Mon compte » : image choisie par l'utilisateur (à la place de l'initiale) et connexion précédente
ALTER TABLE app_users ADD COLUMN avatar TEXT;
ALTER TABLE app_users ADD COLUMN previous_seen TIMESTAMP;
