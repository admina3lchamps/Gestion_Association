/**
 * Onglet Documents : bibliothèque SharePoint consultée via Microsoft Graph, <em>au nom de l'utilisateur connecté</em>
 * (chacun ne voit que ce à quoi il a accès dans SharePoint).
 * <p>
 * {@link asso.gestion.sharepoint.SharePointService} liste, recherche, envoie des fichiers et crée des dossiers dans
 * le dossier racine configuré ({@link asso.gestion.sharepoint.SharePointProperties}, {@code asso.sharepoint.*}),
 * sans jamais en sortir. Le jeton délégué de la connexion est fourni et renouvelé par
 * {@link asso.gestion.sharepoint.AuthorizedClientGraphTokenProvider} ({@link asso.gestion.sharepoint.SharePointConfig}).
 * Les erreurs sont des {@link asso.gestion.sharepoint.SharePointException} avec un message en français.
 * <p>
 * Seule exception au « nom de l'utilisateur » : {@link asso.gestion.sharepoint.SharePointBackupFolder}, dossier des
 * sauvegardes quotidiennes à la racine de la bibliothèque, écrit avec le jeton d'application
 * ({@link asso.gestion.config.GraphAppTokenProvider}) ; il est refusé à toutes les autres opérations de ce paquet.
 * La comptabilité y range aussi, dans ses sous-dossiers, ses justificatifs et le classeur de son export hebdomadaire.
 */
package asso.gestion.sharepoint;
