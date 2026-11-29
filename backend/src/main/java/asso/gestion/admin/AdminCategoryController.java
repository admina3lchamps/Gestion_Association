package asso.gestion.admin;

import asso.gestion.admin.AdminCategoryService.CategoryDto;
import asso.gestion.admin.AdminCategoryService.CategoryPayload;
import asso.gestion.history.ChangeLogService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Catégories (sous-onglets) de l'onglet « Administratif » : droits détaillés dans {@link AdminCategoryService}
 * (lecture : membres ; écritures : bureau, règle générale /api/** de SecurityConfig). Chaque écriture est enregistrée
 * dans l'historique ({@link ChangeLogService}).
 */
@RestController
@RequestMapping("/api/admin-categories")
public class AdminCategoryController {

    private final AdminCategoryService categories;
    private final ChangeLogService changeLog;

    public AdminCategoryController(AdminCategoryService categories, ChangeLogService changeLog) {
        this.categories = categories;
        this.changeLog = changeLog;
    }

    @GetMapping
    public List<CategoryDto> list() {
        return categories.list();
    }

    @PostMapping
    public CategoryDto create(@RequestBody CategoryPayload payload) {
        String name = payload == null || payload.name() == null ? "" : payload.name().trim();
        return changeLog.record("Ajout de la catégorie administrative « " + name + " »", () -> categories.create(payload));
    }

    /** Glisser-déposer : nouvel ordre des catégories (identifiants dans l'ordre voulu), en une seule action de l'Historique. */
    public record OrderPayload(List<Long> ids) {}

    @PutMapping("/order")
    public List<CategoryDto> reorder(@RequestBody(required = false) OrderPayload payload) {
        return changeLog.record("Nouvel ordre des catégories administratives",
                () -> categories.reorder(payload == null ? null : payload.ids()));
    }

    /** Renommage (name) et/ou déplacement (displayOrder : nouvelle position, 1 = première). */
    @PutMapping("/{id}")
    public CategoryDto update(@PathVariable Long id, @RequestBody CategoryPayload payload) {
        String old = categories.name(id);
        String label = payload != null && payload.name() != null && !payload.name().trim().equals(old)
                ? "Catégorie administrative « " + old + " » renommée en « " + payload.name().trim() + " »"
                : "Déplacement de la catégorie administrative « " + old + " »";
        return changeLog.record(label, () -> categories.update(id, payload));
    }

    /** Suppression d'une catégorie vide (sinon 400 avec un message). */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        changeLog.record("Suppression de la catégorie administrative « " + categories.name(id) + " »",
                () -> categories.delete(id));
        return ResponseEntity.noContent().build();
    }
}
