package asso.gestion.festival;

import asso.gestion.admin.AdminEntryController;
import asso.gestion.admin.AdminEntryService.OwnerOption;
import asso.gestion.festival.FestivalAdminDto.Payload;
import asso.gestion.history.ChangeLogService;
import asso.gestion.lock.EditLock.Type;
import asso.gestion.lock.EditLockService;
import asso.gestion.settings.SettingsService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * Administratif de la fête : les routes et les droits de l'Administratif général ({@link AdminEntryController}), sur
 * la table {@code festival_admin_entries} ; droits détaillés dans {@link FestivalAdminService}. Chaque écriture est
 * enregistrée dans l'historique ({@link ChangeLogService}) et refusée si une autre personne a la fiche ouverte
 * ({@link EditLockService}, type {@link Type#FESTIVAL_ADMIN}). Introuvable (404) tant que l'espace « Fête patronale »
 * n'est pas activé.
 */
@RestController
@RequestMapping("/api/festival/administrative")
public class FestivalAdminController {

    public record OwnerPayload(String username, String displayName) {}

    private final SettingsService settings;
    private final FestivalAdminService entries;
    private final ChangeLogService changeLog;
    private final EditLockService locks;

    public FestivalAdminController(SettingsService settings, FestivalAdminService entries, ChangeLogService changeLog,
                                   EditLockService locks) {
        this.settings = settings;
        this.entries = entries;
        this.changeLog = changeLog;
        this.locks = locks;
    }

    @ModelAttribute
    void requireEnabled() {
        if (!settings.festivalEnabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    /** Toutes les fiches. Qui : membres (mot de passe pour le bureau seulement). */
    @GetMapping
    public List<FestivalAdminDto> list() {
        return entries.list();
    }

    /** Qui : membres ; la personne qui crée la fiche en devient propriétaire. */
    @PostMapping
    public FestivalAdminDto create(@RequestBody Payload payload) {
        String name = payload == null || payload.name() == null ? "" : payload.name().trim();
        return changeLog.record("Fête : ajout de la fiche administrative « " + name + " »", () -> entries.create(payload));
    }

    /** Qui : propriétaire, bureau et administrateurs (vérifié par le service). */
    @PutMapping("/{id}")
    public FestivalAdminDto update(@PathVariable long id, @RequestBody Payload payload) {
        locks.checkNotLockedByOther(Type.FESTIVAL_ADMIN, id);
        return changeLog.record("Fête : modification de la fiche administrative « " + entries.name(id) + " »",
                () -> entries.update(id, payload));
    }

    /** Changement de propriétaire. Qui : administrateurs. */
    @PutMapping("/{id}/owner")
    public FestivalAdminDto changeOwner(@PathVariable long id, @RequestBody OwnerPayload owner) {
        String who = owner.username() == null || owner.username().isBlank() ? "aucun"
                : owner.displayName() == null || owner.displayName().isBlank() ? owner.username() : owner.displayName();
        return changeLog.record("Fête : propriétaire de la fiche administrative « " + entries.name(id) + " » : " + who,
                () -> entries.changeOwner(id, owner.username(), owner.displayName()));
    }

    /** Propriétaires possibles. Qui : administrateurs (SecurityConfig). */
    @GetMapping("/owners")
    public List<OwnerOption> owners() {
        return entries.ownerOptions();
    }

    /** Qui : bureau (règle générale de SecurityConfig). */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id) {
        locks.checkNotLockedByOther(Type.FESTIVAL_ADMIN, id);
        changeLog.record("Fête : suppression de la fiche administrative « " + entries.name(id) + " »", () -> entries.delete(id));
        return ResponseEntity.noContent().build();
    }
}
