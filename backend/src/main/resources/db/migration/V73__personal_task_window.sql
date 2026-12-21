-- Sans choix personnel, conserver le comportement de l'installation avant la mise à jour.
ALTER TABLE app_users ADD COLUMN my_tasks_startup BOOLEAN;
