package asso.gestion.lock;

/** Ligne verrouillée par une autre personne (fiche détaillée ouverte) : modification refusée. */
public class EditLockedException extends RuntimeException {

    private final transient EditLock lock;

    public EditLockedException(EditLock lock) {
        super("En cours d'édition par " + lock.displayName() + " : réessayez lorsqu'il ou elle aura terminé.");
        this.lock = lock;
    }

    public EditLock getLock() {
        return lock;
    }
}
