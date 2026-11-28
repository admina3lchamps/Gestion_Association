-- Rappel d'essai, lu par les seuls tests de ImportReplaysInstallationRemindersTests (emplacement Flyway
-- « classpath:db/essai-rappel/{vendor} », que ce seul contexte configure). Il fait ce que ferait le rappel d'une
-- installation : réconcilier les données avec ce qu'elle attend, sans rien changer quand il n'y a rien à reprendre.

-- Reprise d'une ancienne entrée des rubriques masquées sous le nom d'une rubrique du menu (Gym)
UPDATE app_settings SET setting_value = REPLACE(setting_value, 'essai:ancienne', 'bureau:gym')
WHERE setting_key IN ('hidden_nav', 'hidden_nav_mobile') AND setting_value LIKE '%essai:ancienne%';

-- Témoin des tests : un « x » par passage du rappel, seulement si les données portent cette ligne
UPDATE app_settings SET setting_value = setting_value || 'x' WHERE setting_key = 'essai_rappel_passages';

-- Rappel qui insère dans une table à compteur d'identifiants (sans choisir l'identifiant), une seule fois et seulement
-- si les données portent le réglage « essai_rappel_insertion »
INSERT INTO admin_accounts (name)
SELECT 'Ligne du rappel' FROM app_settings
WHERE setting_key = 'essai_rappel_insertion' AND NOT EXISTS (SELECT 1 FROM admin_accounts WHERE name = 'Ligne du rappel');

-- Rappel en erreur (clé obligatoire vidée), seulement si les rubriques masquées portent l'entrée « essai:fautive »
UPDATE app_settings SET setting_key = NULL
WHERE setting_key = 'hidden_nav' AND setting_value LIKE '%essai:fautive%';
