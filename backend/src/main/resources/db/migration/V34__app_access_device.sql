-- V34 : type d'appareil utilisé à chaque ouverture de l'application (rapport hebdomadaire aux administrateurs).
ALTER TABLE app_access ADD COLUMN device_type VARCHAR(16);
