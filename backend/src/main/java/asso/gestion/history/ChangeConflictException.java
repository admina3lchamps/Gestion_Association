package asso.gestion.history;

import java.util.List;

/**
 * Levée lorsqu'une annulation n'est pas possible sans écraser des modifications plus récentes.
 */
public class ChangeConflictException extends RuntimeException {

    private final List<String> conflicts;

    public ChangeConflictException(String message, List<String> conflicts) {
        super(message);
        this.conflicts = conflicts;
    }

    public List<String> getConflicts() {
        return conflicts;
    }
}
