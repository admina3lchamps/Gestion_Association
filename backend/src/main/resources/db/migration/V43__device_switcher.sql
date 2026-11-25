-- V43 : un appareil reçoit les notifications de tous les comptes ouverts sur lui, quel que soit le compte affiché.

-- Empreinte du cookie des comptes mémorisés sur l'appareil (device_accounts.switcher_hash), notée à chaque
-- enregistrement de l'appareil par une session connectée : elle relie l'appareil des notifications aux comptes du menu
-- du compte. NULL : appareil sans compte mémorisé (seul le compte qui l'a enregistré reçoit ses notifications).
-- Colonne facultative : la version précédente de l'application l'ignore.
ALTER TABLE user_devices ADD COLUMN switcher_hash VARCHAR(64);
CREATE INDEX idx_user_devices_switcher ON user_devices (switcher_hash);
