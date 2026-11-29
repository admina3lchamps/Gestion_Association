package asso.gestion.history;

import java.time.LocalDateTime;

/**
 * Une action de la personne connectée qu'elle peut encore annuler elle-même (bouton « Annuler » de la barre du haut) :
 * rien d'autre que ce qu'elle a fait, sans le détail des lignes (réservé à l'Historique des administrateurs).
 */
public record OwnChangeDto(long id, LocalDateTime createdAt, String label) {
}
