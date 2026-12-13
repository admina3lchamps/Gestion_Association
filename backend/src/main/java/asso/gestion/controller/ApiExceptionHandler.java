package asso.gestion.controller;

import asso.gestion.accounting.AccountingClosedException;
import asso.gestion.history.ChangeConflictException;
import asso.gestion.lock.EditLockedException;
import asso.gestion.service.SeasonReadOnlyException;
import asso.gestion.security.ApiPaths;
import asso.gestion.sharepoint.SharePointException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.BindException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.util.DisconnectedClientHelper;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Map;

/**
 * Traduction des exceptions en réponses JSON {@code {"message": …}} affichées par l'interface :
 * <ul>
 *   <li>409 : conflit d'annulation (historique), ligne en cours d'édition par une autre personne, saison terminée
 *       (lecture seule), exercice comptable clos ou pas encore ouvert, contrainte de base de données ;</li>
 *   <li>400 : {@link IllegalArgumentException} (donnée invalide : le message est écrit pour l'utilisateur) ;</li>
 *   <li>500 : toute autre erreur imprévue d'une route {@code /api/} ({@link #unexpected}) — journalisée avec sa pile d'appels et une référence,
 *       rappelée dans le message pour retrouver la ligne du journal.</li>
 * </ul>
 * Les refus de droits ({@code AccessDeniedException}) sont traités par Spring Security (403), et les erreurs que
 * Spring MVC sait traduire (404, 405, corps illisible…) gardent leur code : {@link #handledElsewhere}.
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);
    private static final SecureRandom RANDOM = new SecureRandom();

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

    /**
     * Erreur imprévue (requête refusée par la base, bogue…) : journalisée avec sa pile d'appels, et réponse JSON que
     * l'interface affiche, plutôt qu'une page d'erreur muette. Le message ne dit rien de la cause (ni requête, ni
     * donnée) ; sa référence permet de retrouver la ligne du journal (« Erreur inattendue (réf. …) »).
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> unexpected(Exception e, HttpServletRequest request,
                                                          HttpServletResponse response) throws Exception {
        String path = ApiPaths.of(request);
        if (!path.startsWith("/api/") || handledElsewhere(e) || response.isCommitted()) {
            // Laissée aux autres traitements de Spring (pages, Spring Security, codes 4xx de Spring MVC, client parti)
            throw e;
        }
        String reference = HexFormat.of().withUpperCase().toHexDigits(RANDOM.nextInt());
        log.error("Erreur inattendue (réf. {}) : {} {}", reference, request.getMethod(), path, e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of(
                "message", "Erreur du serveur : l'opération n'a pas abouti. Si elle se reproduit, signalez-la à un "
                        + "administrateur (référence " + reference + ").",
                "reference", reference));
    }

    /** Exceptions dont Spring tire lui-même la bonne réponse (401, 403, 4xx de Spring MVC, {@code @ResponseStatus}). */
    private static boolean handledElsewhere(Exception e) {
        return e instanceof AccessDeniedException || e instanceof AuthenticationException
                || e instanceof ErrorResponse
                || e instanceof HttpMessageNotReadableException || e instanceof TypeMismatchException
                || e instanceof BindException
                || AnnotatedElementUtils.hasAnnotation(e.getClass(), ResponseStatus.class)
                || DisconnectedClientHelper.isClientDisconnectedException(e);
    }
}
