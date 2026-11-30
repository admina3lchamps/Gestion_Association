package asso.gestion.accounting;

/**
 * Écriture refusée parce que son exercice est clos, ou qu'aucun exercice ouvert ne couvre sa date : réponse 409 avec
 * ce message, qui dit quoi faire (ApiExceptionHandler).
 */
public class AccountingClosedException extends RuntimeException {
    public AccountingClosedException(String message) {
        super(message);
    }
}
