package asso.gestion.admin;

import asso.gestion.history.ChangeLogService;
import asso.gestion.lock.EditLock.Type;
import asso.gestion.lock.EditLockService;
import asso.gestion.model.AdminAccount;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Onglet « Administratif » : droits détaillés dans {@link AdminEntryService}.
 * Chaque écriture est enregistrée dans l'historique ({@link ChangeLogService}) et refusée si une autre personne
 * a la fiche ouverte ({@link EditLockService}).
 */
@RestController
@RequestMapping("/api/admin-accounts")
public class AdminEntryController {

    public record OwnerPayload(String username, String displayName) {}

    private final AdminEntryService entries;
    private final ChangeLogService changeLog;
    private final EditLockService locks;

    public AdminEntryController(AdminEntryService entries, ChangeLogService changeLog, EditLockService locks) {
        this.entries = entries;
        this.changeLog = changeLog;
        this.locks = locks;
    }

    @GetMapping
    public List<AdminEntryDto> list() {
        return entries.list();
    }

    @PostMapping
    public AdminEntryDto create(@RequestBody AdminAccount entry) {
        return changeLog.record("Ajout de l'entrée administrative « " + entry.getName() + " »", () -> entries.create(entry));
    }

    @PutMapping("/{id}")
    public AdminEntryDto update(@PathVariable Long id, @RequestBody AdminAccount entry) {
        locks.checkNotLockedByOther(Type.ADMIN, id);
        return changeLog.record("Modification de l'entrée administrative « " + entries.name(id) + " »",
                () -> entries.update(id, entry));
    }

    /** Changement de propriétaire (administrateurs uniquement). */
    @PutMapping("/{id}/owner")
    public AdminEntryDto changeOwner(@PathVariable Long id, @RequestBody OwnerPayload owner) {
        String who = owner.username() == null || owner.username().isBlank() ? "aucun"
                : owner.displayName() == null || owner.displayName().isBlank() ? owner.username() : owner.displayName();
        return changeLog.record("Propriétaire de l'entrée administrative « " + entries.name(id) + " » : " + who,
                () -> entries.changeOwner(id, owner.username(), owner.displayName()));
    }

    /** Propriétaires possibles (administrateurs uniquement, SecurityConfig). */
    @GetMapping("/owners")
    public List<AdminEntryService.OwnerOption> owners() {
        return entries.ownerOptions();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        locks.checkNotLockedByOther(Type.ADMIN, id);
        changeLog.record("Suppression de l'entrée administrative « " + entries.name(id) + " »", () -> entries.delete(id));
        return ResponseEntity.noContent().build();
    }
}
