-- V31 : notifications « push » (Firebase Cloud Messaging).

-- Jeton FCM de l'appareil : sert uniquement à lui envoyer un signal de réveil (sans contenu) ; l'appareil vient
-- ensuite chercher ses notifications auprès du serveur. NULL : appareil sans push (interrogation périodique).
ALTER TABLE user_devices ADD COLUMN push_token VARCHAR(4096);

-- Date d'envoi du signal de réveil pour l'affichage en cours ; NULL : signal à envoyer dès que remind_at est atteint
-- (remis à NULL par « Me le rappeler demain » et quand la notification repart de zéro).
ALTER TABLE user_notifications ADD COLUMN pushed_at TIMESTAMP;
