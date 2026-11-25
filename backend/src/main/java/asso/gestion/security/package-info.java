/**
 * Connexion Microsoft 365 (Entra ID) et droits d'accès.
 * <ul>
 *   <li>Connexion OIDC ; l'application s'authentifie auprès d'Entra ID par <b>certificat</b> (assertion client
 *       signée, {@link asso.gestion.security.EntraClientCertificate},
 *       {@link asso.gestion.security.EntraClientAuthenticationConfig}), sans secret ;</li>
 *   <li>rôles calculés à la connexion à partir des groupes Microsoft 365
 *       ({@link asso.gestion.security.EntraGroupsOidcUserService}) : MEMBRE (membres), BUREAU, ADMIN — cumulatifs,
 *       voir {@link asso.gestion.security.Roles} ;</li>
 *   <li>{@link asso.gestion.security.SecurityConfig} : règles d'accès par URL. <b>L'ordre des règles compte</b>
 *       (la première qui correspond s'applique) : une nouvelle route doit être placée avant les règles générales ;</li>
 *   <li>{@link asso.gestion.security.ReadOnlyModeFilter} : mode lecture seule (Paramètres) ;
 *       {@link asso.gestion.security.ViewAsReadOnlyFilter} : « vue comme » une personne, en consultation seule ;</li>
 *   <li>{@link asso.gestion.security.AuthController} : {@code /api/me} (identité et droits effectifs), changement
 *       de profil de visualisation par un administrateur (vue Admin / Bureau / Membre, ou comme une personne
 *       précise), pages d'erreur de connexion ;</li>
 *   <li>{@link asso.gestion.security.CurrentUserService} : utilisateur courant, à utiliser partout dans le code.</li>
 * </ul>
 */
package asso.gestion.security;
