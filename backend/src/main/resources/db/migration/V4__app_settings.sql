-- Paramètres généraux de l'application (modifiables par les administrateurs)
CREATE TABLE app_settings (
    setting_key   VARCHAR(100) PRIMARY KEY,
    setting_value VARCHAR(1000) NOT NULL
);
