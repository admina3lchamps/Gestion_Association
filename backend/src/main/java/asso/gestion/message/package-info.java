/**
 * Messages du bureau aux utilisateurs : fenêtre à l'ouverture de l'application, bandeau pour le message épinglé et
 * historique personnel (📢).
 * <p>
 * {@link asso.gestion.message.UserMessageService} gère les messages (entité
 * {@link asso.gestion.message.UserMessage}) et ce que chacun a masqué ou effacé (table
 * {@code user_message_dismissals}) ; {@link asso.gestion.message.UserMessageController} ({@code /api/messages})
 * réserve la gestion au bureau. Le mail du bureau à tous les membres est dans {@link asso.gestion.mail}.
 */
package asso.gestion.message;
