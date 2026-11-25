package asso.gestion.lock;

import asso.gestion.lock.EditLock.Type;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Verrous d'édition temporaires, conservés en mémoire : l'application tourne sur une seule instance
 * (comme la session de connexion). Un verrou expire s'il n'est pas renouvelé (navigateur fermé, réseau coupé…).
 */
@Service
public class EditLockService {

    /** Durée de vie d'un verrou sans renouvellement (la fiche ouverte le renouvelle toutes les 30 s). */
    static final Duration TTL = Duration.ofSeconds(90);

    private final ConcurrentMap<String, EditLock> locks = new ConcurrentHashMap<>();
    private final CurrentUserService currentUser;
    private final Clock clock;

    @Autowired
    public EditLockService(CurrentUserService currentUser) {
        this(currentUser, Clock.systemUTC());
    }

    EditLockService(CurrentUserService currentUser, Clock clock) {
        this.currentUser = currentUser;
        this.clock = clock;
    }

    /** Fiches qu'un même compte peut tenir ouvertes en même temps : au-delà, il bloquerait les autres sans limite. */
    static final int MAX_LOCKS_PER_USER = 5;

    /** Trop de fiches ouvertes par le même compte (message affiché tel quel). */
    public static class TooManyLocksException extends IllegalArgumentException {
        public TooManyLocksException() {
            super("Trop de fiches ouvertes en même temps (" + MAX_LOCKS_PER_USER + " au plus) : fermez-en une");
        }
    }

    /** Verrous actifs (toutes personnes confondues). */
    public List<EditLock> active() {
        Instant now = clock.instant();
        locks.values().removeIf(l -> !l.expiresAt().isAfter(now));
        return locks.values().stream()
                .sorted(Comparator.comparing(EditLock::type).thenComparingLong(EditLock::id))
                .toList();
    }

    /**
     * Pose ou renouvelle le verrou de l'utilisateur courant.
     *
     * @throws EditLockedException si une autre personne édite déjà la ligne
     */
    public EditLock acquire(Type type, long id) {
        CurrentUser user = currentUser.current();
        Instant now = clock.instant();
        String wantedKey = key(type, id);
        long held = locks.entrySet().stream().filter(e -> !e.getKey().equals(wantedKey) && e.getValue().expiresAt().isAfter(now)
                && sameUser(e.getValue(), user)).count();
        if (held >= MAX_LOCKS_PER_USER) {
            throw new TooManyLocksException();
        }
        EditLock wanted = new EditLock(type.key(), id, user.username(), user.displayName(), now.plus(TTL));
        EditLock result = locks.compute(key(type, id), (k, existing) ->
                existing == null || !existing.expiresAt().isAfter(now) || sameUser(existing, user) ? wanted : existing);
        if (result != wanted) {
            throw new EditLockedException(result);
        }
        return result;
    }

    /** Libère le verrou s'il appartient à l'utilisateur courant. */
    public void release(Type type, long id) {
        CurrentUser user = currentUser.current();
        locks.computeIfPresent(key(type, id), (k, existing) -> sameUser(existing, user) ? null : existing);
    }

    /** Verrou actif d'une autre personne sur la ligne, s'il existe. */
    public Optional<EditLock> lockedByOther(Type type, long id) {
        EditLock lock = locks.get(key(type, id));
        if (lock == null || !lock.expiresAt().isAfter(clock.instant())) {
            return Optional.empty();
        }
        return sameUser(lock, currentUser.current()) ? Optional.empty() : Optional.of(lock);
    }

    /**
     * Refuse la modification d'une ligne en cours d'édition par une autre personne.
     *
     * @throws EditLockedException si la ligne est verrouillée par quelqu'un d'autre
     */
    public void checkNotLockedByOther(Type type, Long id) {
        if (id != null) {
            lockedByOther(type, id).ifPresent(lock -> {
                throw new EditLockedException(lock);
            });
        }
    }

    private static boolean sameUser(EditLock lock, CurrentUser user) {
        return lock.username().equalsIgnoreCase(user.username());
    }

    private static String key(Type type, long id) {
        return type.key() + ":" + id;
    }
}
