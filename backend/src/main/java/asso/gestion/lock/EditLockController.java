package asso.gestion.lock;

import asso.gestion.safety.ActivityMonitor;
import asso.gestion.admin.AdminEntryService;
import asso.gestion.festival.FestivalAdminService;
import asso.gestion.lock.EditLock.Type;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import asso.gestion.service.SeasonService;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Verrous d'édition : la fiche détaillée d'une ligne pose un verrou (renouvelé tant qu'elle est ouverte),
 * les autres personnes voient « En cours d'édition par … » et ne peuvent pas modifier la ligne.
 * <p>
 * Ouvert à tous les membres (SecurityConfig) ; les droits sont vérifiés ici selon le type de ligne. Les services
 * métier appellent {@link EditLockService#checkNotLockedByOther} avant chaque modification.
 * <p>
 * Une ligne d'une saison terminée (tâche, activité, membre, adhérent) ne se verrouille pas : sa fiche s'ouvre en
 * consultation, et personne ne doit y lire « En cours d'édition par … ».
 */
@RestController
@RequestMapping("/api/locks")
public class EditLockController {

    public record LockDto(String type, long id, String displayName, boolean mine, Instant expiresAt) {}

    private final EditLockService locks;
    private final CurrentUserService currentUser;
    private final AdminEntryService adminEntries;
    private final FestivalAdminService festivalAdminEntries;
    private final ActivityMonitor monitor;
    private final SeasonService seasons;
    private final JdbcTemplate jdbc;

    public EditLockController(EditLockService locks, CurrentUserService currentUser, AdminEntryService adminEntries,
                              FestivalAdminService festivalAdminEntries, ActivityMonitor monitor, SeasonService seasons,
                              JdbcTemplate jdbc) {
        this.festivalAdminEntries = festivalAdminEntries;
        this.seasons = seasons;
        this.jdbc = jdbc;
        this.monitor = monitor;
        this.locks = locks;
        this.currentUser = currentUser;
        this.adminEntries = adminEntries;
    }

    /** Verrous actifs de toutes les personnes ({@code mine} = posé par l'utilisateur courant). */
    @GetMapping
    public List<LockDto> list() {
        String me = currentUser.current().username();
        return locks.active().stream().map(l -> toDto(l, me)).toList();
    }

    /** Pose ou renouvelle le verrou ; 409 avec le nom de la personne qui édite si la ligne est déjà verrouillée. */
    @PutMapping("/{type}/{id}")
    public LockDto acquire(@PathVariable String type, @PathVariable long id) {
        Type t = Type.parse(type);
        CurrentUser user = currentUser.current();
        // Mêmes droits que pour la modification : événements et adhérents réservés au bureau,
        // entrées administratives (générales et de la fête) au bureau et à leur propriétaire
        if ((t == Type.EVENT || t == Type.ADHERENT) && !user.bureau()) {
            throw new AccessDeniedException("Modification réservée aux membres du bureau");
        }
        if (t == Type.ADMIN && !adminEntries.canEdit(id)) {
            throw new AccessDeniedException("Seuls le propriétaire de l'entrée, le bureau et les administrateurs peuvent la modifier");
        }
        if (t == Type.FESTIVAL_ADMIN && !festivalAdminEntries.canEdit(id)) {
            throw new AccessDeniedException("Seuls le propriétaire de la fiche, le bureau et les administrateurs peuvent la modifier");
        }
        // … et saison non terminée (SeasonReadOnlyException → 409, sans « lockedBy » : personne n'édite la ligne)
        seasonOf(t, id).ifPresent(seasons::requireEditable);
        try {
            return toDto(locks.acquire(t, id), user.username());
        } catch (EditLockService.TooManyLocksException e) {
            monitor.alert(user.username(), ActivityMonitor.Signal.LOCKS, "plus de " + EditLockService.MAX_LOCKS_PER_USER
                    + " fiches tenues ouvertes en même temps (les autres ne peuvent pas les modifier)");
            throw e;
        }
    }

    /** Libère le verrou (sans effet s'il appartient à quelqu'un d'autre). */
    @DeleteMapping("/{type}/{id}")
    public ResponseEntity<Void> release(@PathVariable String type, @PathVariable long id) {
        locks.release(Type.parse(type), id);
        return ResponseEntity.noContent().build();
    }

    /** Saison de la ligne ; vide pour un type commun à toutes les saisons (« À faire », Administratif, celui de la fête) ou une ligne inconnue. */
    private Optional<Long> seasonOf(Type type, long id) {
        String sql = switch (type) {
            case TASK -> "SELECT e.season_id FROM planning_tasks t JOIN association_events e ON e.id = t.event_id WHERE t.id = ?";
            case EVENT -> "SELECT season_id FROM association_events WHERE id = ?";
            case MEMBER -> "SELECT season_id FROM members WHERE id = ?";
            case ADHERENT -> "SELECT season_id FROM adherents WHERE id = ?";
            case ADMIN, TODO, FESTIVAL_ADMIN -> null;
        };
        return sql == null ? Optional.empty() : jdbc.queryForList(sql, Long.class, id).stream().findFirst();
    }

    private static LockDto toDto(EditLock lock, String me) {
        return new LockDto(lock.type(), lock.id(), lock.displayName(), lock.username().equalsIgnoreCase(me), lock.expiresAt());
    }
}
