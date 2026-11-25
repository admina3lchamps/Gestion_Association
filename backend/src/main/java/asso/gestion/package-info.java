/**
 * Application « Gestion Association », gestion d'une association : planning des activités par saison, membres et présences,
 * onglets « À faire », « Adhérents » (cotisations), « Administratif », CR, Documents (SharePoint), messages du bureau et mails.
 * <p>
 * Organisation : un paquet par fonction (admin, adherent, comment, todo, mail…) contenant son contrôleur REST et son service ;
 * le cœur du planning est réparti entre {@code controller}, {@code service}, {@code model}, {@code repository} et
 * {@code dto}. Briques transverses : {@code security} (connexion et droits), {@code history} (historique et
 * annulation de toute écriture), {@code lock} (verrous d'édition), {@code crypto} (mots de passe chiffrés).
 * <p>
 * Le schéma de la base est géré par Flyway ({@code src/main/resources/db/migration}).
 */
package asso.gestion;
