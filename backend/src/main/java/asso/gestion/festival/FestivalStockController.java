package asso.gestion.festival;

import asso.gestion.settings.SettingsService;
import asso.gestion.stock.StockCategoryService.NamePayload;
import asso.gestion.stock.StockCategoryService.OrderPayload;
import asso.gestion.stock.StockCategoryService.RenamePayload;
import asso.gestion.stock.StockController;
import asso.gestion.stock.StockExportService;
import asso.gestion.stock.StockService;
import asso.gestion.stock.StockService.StockItemDto;
import asso.gestion.stock.StockService.StockItemPayload;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static asso.gestion.stock.StockService.Inventory.FESTIVAL;

/**
 * Stock de la fête : les mêmes routes et les mêmes droits que le stock général ({@link StockController}), sur les
 * tables {@code festival_stock_items} et {@code festival_stock_categories}. Ajout, modification, ajustement rapide,
 * ordre et catégories : membres ; suppression et export : bureau (SecurityConfig). Introuvable (404) tant que
 * l'espace « Fête patronale » n'est pas activé.
 */
@RestController
@RequestMapping("/api/festival/stocks")
public class FestivalStockController {
    private final SettingsService settings;
    private final StockService stocks;
    private final StockExportService exports;
    private final FestivalStockCategoryService categories;

    public FestivalStockController(SettingsService settings, StockService stocks, StockExportService exports,
                                   FestivalStockCategoryService categories) {
        this.settings = settings;
        this.stocks = stocks;
        this.exports = exports;
        this.categories = categories;
    }

    @ModelAttribute
    void requireEnabled() {
        if (!settings.festivalEnabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    @GetMapping
    public List<StockItemDto> list() {
        return stocks.listAll(FESTIVAL);
    }

    @PostMapping
    public StockItemDto create(@RequestBody StockItemPayload payload) {
        return stocks.create(FESTIVAL, payload);
    }

    /** Nouvel ordre de la liste (glisser-déposer). Qui : membres. */
    @PutMapping("/order")
    public List<StockItemDto> reorder(@RequestBody StockController.OrderPayload payload) {
        return stocks.reorder(FESTIVAL, payload == null ? null : payload.ids());
    }

    /** Modification d'un article, et ajustement rapide (− / +) avec la seule quantité. Qui : membres. */
    @PutMapping("/{id}")
    public StockItemDto update(@PathVariable long id, @RequestBody StockItemPayload payload) {
        return stocks.update(FESTIVAL, id, payload);
    }

    /** Qui : bureau (règle générale de SecurityConfig). */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id) {
        stocks.delete(FESTIVAL, id);
    }

    /** Export Excel téléchargé sur l'appareil, même présentation que le stock général. Qui : bureau. */
    @GetMapping("/export")
    public ResponseEntity<byte[]> export() {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + exports.fileName(FESTIVAL) + "\"")
                .contentType(MediaType.parseMediaType(StockExportService.CONTENT_TYPE))
                .body(exports.workbook(FESTIVAL));
    }

    /** Catégories dans l'ordre affiché. Qui : membres. */
    @GetMapping("/categories")
    public List<String> categories() {
        return categories.list();
    }

    /** Ajoute une catégorie, à la fin. Qui : membres. Rend la liste, comme les deux routes suivantes. */
    @PostMapping("/categories")
    public List<String> addCategory(@RequestBody(required = false) NamePayload payload) {
        return categories.add(payload == null ? null : payload.name());
    }

    /** Glisser-déposer : nouvel ordre des catégories. Qui : membres. */
    @PutMapping("/categories/order")
    public List<String> reorderCategories(@RequestBody(required = false) OrderPayload payload) {
        return categories.reorder(payload == null ? null : payload.names());
    }

    /** Renomme une catégorie ; ses articles (de la fête seulement) suivent. Qui : membres. */
    @PutMapping("/categories/rename")
    public List<String> renameCategory(@RequestBody(required = false) RenamePayload payload) {
        return categories.rename(payload == null ? null : payload.from(), payload == null ? null : payload.to());
    }

    /** Supprime une catégorie sans article. Qui : bureau (règle générale de SecurityConfig). */
    @DeleteMapping("/categories")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteCategory(@RequestParam(required = false) String name) {
        categories.delete(name);
    }
}
