/**
 * Historique des modifications et annulation (onglet Historique des administrateurs, bouton « Annuler » de chacun).
 * <p>
 * {@link asso.gestion.history.ChangeLogService#record} exécute une écriture dans une transaction, compare l'état
 * des tables métier avant et après, et enregistre les lignes modifiées (JSON avant / après) dans {@code change_log} et
 * {@code change_log_row}. {@link asso.gestion.history.ChangeLogService#undo} restaure l'état « avant » ;
 * {@link asso.gestion.history.ChangeConflictException} signale qu'une modification plus récente touche les mêmes
 * données. {@link asso.gestion.history.ChangeLogService#restoreTo} remonte les actions après une date, dans les
 * limites du journal : 30 jours ou les 100 dernières entrées de chacun, plafonnées à 2 000 par personne.
 * Chaque membre choisit parmi ses dix dernières actions encore annulables des 24 dernières heures par le bouton
 * « Annuler » de la barre du haut ({@link asso.gestion.history.MyChangesController}, {@code /api/my-changes}).
 * <p>
 * Les écritures métier passent par {@code changeLog.record(...)}. Exception : pour ne pas pouvoir rétablir les
 * champs effacés, {@link asso.gestion.history.PrivacyPurgeService} traite les anciennes fiches et leurs versions
 * sous le même verrou, sans nouvelle copie, et ne laisse qu'une mention.
 * <p>
 * {@link asso.gestion.history.AuthorAccountConversion} retrouve dans l'Historique, par l'identifiant de la ligne et
 * jamais par un nom, le compte de l'auteur des comptes rendus, messages du bureau et « À faire » écrits avant qu'il
 * soit enregistré avec eux (V66) — seulement quand l'Historique ne laisse aucun doute.
 */
package asso.gestion.history;
