package asso.gestion.festival;

import asso.gestion.admin.AdminCategoryController;
import asso.gestion.admin.AdminCategoryController.OrderPayload;
import asso.gestion.admin.AdminCategoryService.CategoryDto;
import asso.gestion.admin.AdminCategoryService.CategoryPayload;
import asso.gestion.history.ChangeLogService;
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
 * Catégories (sous-onglets) de l'Administratif de la fête : même contrat que {@link AdminCategoryController}, sur la
 * table {@code festival_admin_categories} (lecture : membres ; écritures : bureau, règle générale /api/** de
 * SecurityConfig). Chaque écriture est enregistrée dans l'historique. Introuvable (404) tant que l'espace « Fête
 * patronale » n'est pas activé.
 */
@RestController
@RequestMapping("/api/festival/administrative/categories")
public class FestivalAdminCategoryController {

    private final SettingsService settings;
    private final FestivalAdminCategoryService categories;
    private final ChangeLogService changeLog;

    public FestivalAdminCategoryController(SettingsService settings, FestivalAdminCategoryService categories,
                                           ChangeLogService changeLog) {
        this.settings = settings;
        this.categories = categories;
        this.changeLog = changeLog;
    }

    @ModelAttribute
    void requireEnabled() {
        if (!settings.festivalEnabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    @GetMapping
    public List<CategoryDto> list() {
        return categories.list();
    }

    @PostMapping
    public CategoryDto create(@RequestBody CategoryPayload payload) {
        String name = payload == null || payload.name() == null ? "" : payload.name().trim();
        return changeLog.record("Fête : ajout de la catégorie administrative « " + name + " »", () -> categories.create(payload));
    }

    /** Glisser-déposer : nouvel ordre des catégories (identifiants dans l'ordre voulu), en une seule action de l'Historique. */
    @PutMapping("/order")
    public List<CategoryDto> reorder(@RequestBody(required = false) OrderPayload payload) {
        return changeLog.record("Fête : nouvel ordre des catégories administratives",
                () -> categories.reorder(payload == null ? null : payload.ids()));
    }

    /** Renommage (name) et/ou déplacement (displayOrder : nouvelle position, 1 = première). */
    @PutMapping("/{id}")
    public CategoryDto update(@PathVariable Long id, @RequestBody CategoryPayload payload) {
        String old = categories.name(id);
        String label = payload != null && payload.name() != null && !payload.name().trim().equals(old)
                ? "Fête : catégorie administrative « " + old + " » renommée en « " + payload.name().trim() + " »"
                : "Fête : déplacement de la catégorie administrative « " + old + " »";
        return changeLog.record(label, () -> categories.update(id, payload));
    }

    /** Suppression d'une catégorie vide (sinon 400 avec un message). */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        changeLog.record("Fête : suppression de la catégorie administrative « " + categories.name(id) + " »",
                () -> categories.delete(id));
        return ResponseEntity.noContent().build();
    }
}
