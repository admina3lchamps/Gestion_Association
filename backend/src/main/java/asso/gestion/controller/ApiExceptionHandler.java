package asso.gestion.controller;

import asso.gestion.accounting.AccountingClosedException;
import asso.gestion.history.ChangeConflictException;
import asso.gestion.lock.EditLockedException;
import asso.gestion.service.SeasonReadOnlyException;
import asso.gestion.security.ApiPaths;
import asso.gestion.sharepoint.SharePointException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

/**
 * Traduction des exceptions en réponses JSON {@code {"message": …}} affichées par l'interface :
 * <ul>
 *   <li>409 : conflit d'annulation (historique), ligne en cours d'édition par une autre personne, saison terminée
 *       (lecture seule), exercice comptable clos ou pas encore ouvert, contrainte de base de données ;</li>
 *   <li>400 : {@link IllegalArgumentException} (donnée invalide : le message est écrit pour l'utilisateur).</li>
 * </ul>
 * Les refus de droits ({@code AccessDeniedException}) sont traités par Spring Security (403).
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(ChangeConflictException.class)
    public ResponseEntity<Map<String, Object>> conflict(ChangeConflictException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("message", e.getMessage(), "conflicts", e.getConflicts()));
    }

    @ExceptionHandler(EditLockedException.class)
    public ResponseEntity<Map<String, Object>> locked(EditLockedException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("message", e.getMessage(), "lockedBy", e.getLock().displayName()));
    }

    @ExceptionHandler(SeasonReadOnlyException.class)
    public ResponseEntity<Map<String, Object>> seasonReadOnly(SeasonReadOnlyException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", e.getMessage()));
    }

    @ExceptionHandler(AccountingClosedException.class)
    public ResponseEntity<Map<String, Object>> accountingClosed(AccountingClosedException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", e.getMessage()));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, Object>> integrity(DataIntegrityViolationException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("message", "Opération impossible : elle entre en conflit avec des données existantes "
                        + "(par exemple un nom déjà utilisé)."));
    }

    /**
     * Refus ou panne de SharePoint (Documents, export des stocks, pièces jointes) : le code et le message de
     * {@link SharePointException} sont transmis. Un 403 ou un 404 venu de SharePoint tient aux droits du dossier, pas à
     * une action réservée : il ne compte pas dans les « refus répétés » ({@code RefusalMonitorFilter}).
     */
    @ExceptionHandler(SharePointException.class)
    public ResponseEntity<Map<String, Object>> sharePoint(SharePointException e, HttpServletRequest request) {
        request.setAttribute(ApiPaths.EXPECTED_REFUSAL, Boolean.TRUE);
        return ResponseEntity.status(e.getStatus()).body(Map.of("message", e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
    }
}
