/**
 * Sauvegarde complète des données (Administration › Sauvegarde, administrateurs uniquement).
 * <p>
 * {@link asso.gestion.backup.BackupService} exporte les tables métier (sans l'Historique, la messagerie, les
 * notifications, les appareils enregistrés, les connexions échouées ni le suivi d'activité) dans un fichier JSON (mots de passe
 * « Administratif » en clair : fichier à conserver en lieu sûr) et réimporte un tel fichier en remplaçant toutes les
 * données, dans une seule transaction enregistrée dans l'historique. L'import peut donc être annulé, mais pour les
 * seules tables suivies par l'Historique : la galerie photos, les comptes, leurs liens avec les membres et les
 * paramètres restent ceux du fichier importé (une sauvegarde sans galerie laisse la galerie en place).
 * {@link asso.gestion.backup.BackupController} expose {@code /api/backup/export} et {@code /api/backup/import}.
 * {@link asso.gestion.backup.BackupName} ({@code ORG_BACKUP_NAME}, par défaut {@code gestion-association}) donne le
 * format du fichier ({@code <nom>-backup}, exigé à l'import), le nom du fichier exporté et celui des fichiers déposés
 * dans SharePoint.
 * <p>
 * Sauvegarde quotidienne : {@link asso.gestion.backup.SharePointBackupService} dépose ce même fichier dans le dossier
 * SharePoint « Sauvegardes_Application », à la racine de la bibliothèque (hors de l'arborescence de Ressources › Documents), au
 * nom de l'application — permission d'application Microsoft Graph sur les fichiers, à accorder une fois dans Entra ID.
 * Chaque nuit à 3 h 15 en production ({@link asso.gestion.backup.BackupScheduler}), ou à la demande
 * ({@code POST /api/backup/sharepoint}) ; 30 fichiers gardés ; état (dernière réussite, dernière erreur) dans les
 * réglages, lu par {@code GET /api/backup/sharepoint} et par le rapport hebdomadaire des administrateurs.
 * <p>
 * Sous {@code /api/backup} se trouve aussi l'export planifié de la comptabilité dans SharePoint
 * ({@code /api/backup/accounting-export}, {@link asso.gestion.accounting.WeeklyExportController}) : même dossier
 * réservé, même jeton d'application, mêmes droits (administrateurs), même mécanique d'état — mais c'est la
 * comptabilité qui le réalise.
 */
package asso.gestion.backup;
