package asso.gestion.stock;

import asso.gestion.stock.StockService.StockItemDto;
import asso.gestion.stock.StockService.StockItemPayload;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/stocks")
public class StockController {

    /** Nouvel ordre de la liste (glisser-déposer) : identifiants dans l'ordre voulu. */
    public record OrderPayload(List<Long> ids) {}

    private final StockService stockService;
    private final StockExportService exports;
    private final StockCategoryService categories;

    public StockController(StockService stockService, StockExportService exports, StockCategoryService categories) {
        this.stockService = stockService;
        this.exports = exports;
        this.categories = categories;
    }

    /** Export Excel téléchargé sur l'appareil. Qui : bureau (SecurityConfig). */
    @GetMapping("/export")
    public ResponseEntity<byte[]> export() {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + exports.fileName() + "\"")
                .contentType(MediaType.parseMediaType(StockExportService.CONTENT_TYPE))
                .body(exports.workbook());
    }

    /** Export Excel déposé dans le dossier SharePoint « Stocks ». Qui : bureau. */
    @PostMapping("/export/sharepoint")
    public StockExportService.SharePointExport exportToSharePoint() {
        return exports.exportToSharePoint();
    }

    /** Catégories dans l'ordre affiché (fenêtre « Catégories… », onglets, liste de la fiche). Qui : membres. */
    @GetMapping("/categories")
    public List<String> categories() {
        return categories.list();
    }

    /** Ajoute une catégorie, à la fin. Qui : membres. Rend la liste, comme les deux routes suivantes. */
    @PostMapping("/categories")
    public List<String> addCategory(@RequestBody(required = false) StockCategoryService.NamePayload payload) {
        return categories.add(payload == null ? null : payload.name());
    }

    /** Glisser-déposer : nouvel ordre des catégories. Qui : membres. */
    @PutMapping("/categories/order")
    public List<String> reorderCategories(@RequestBody(required = false) StockCategoryService.OrderPayload payload) {
        return categories.reorder(payload == null ? null : payload.names());
    }

    /** Renomme une catégorie ; ses articles suivent. Qui : membres. */
    @PutMapping("/categories/rename")
    public List<String> renameCategory(@RequestBody(required = false) StockCategoryService.RenamePayload payload) {
        return categories.rename(payload == null ? null : payload.from(), payload == null ? null : payload.to());
    }

    /** Supprime une catégorie sans article. Qui : bureau (règle générale de SecurityConfig). */
    @DeleteMapping("/categories")
    public ResponseEntity<Void> deleteCategory(@RequestParam(required = false) String name) {
        categories.delete(name);
        return ResponseEntity.noContent().build();
    }

    @GetMapping
    public List<StockItemDto> list() {
        return stockService.listAll();
    }

    @PostMapping
    public StockItemDto create(@RequestBody StockItemPayload payload) {
        return stockService.create(payload);
    }

    @PutMapping("/order")
    public List<StockItemDto> reorder(@RequestBody OrderPayload payload) {
        return stockService.reorder(payload == null ? null : payload.ids());
    }

    @PutMapping("/{id}")
    public StockItemDto update(@PathVariable long id, @RequestBody StockItemPayload payload) {
        return stockService.update(id, payload);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id) {
        stockService.delete(id);
        return ResponseEntity.noContent().build();
    }
}
