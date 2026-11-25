package asso.gestion.service;

/**
 * Levée lorsqu'on tente de modifier une saison terminée (conservée en consultation seule).
 */
public class SeasonReadOnlyException extends RuntimeException {
    public SeasonReadOnlyException(String message) {
        super(message);
    }
}
