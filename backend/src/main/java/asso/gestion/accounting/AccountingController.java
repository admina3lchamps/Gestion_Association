package asso.gestion.accounting;

import asso.gestion.accounting.AccountingService.AccountPayload;
import asso.gestion.accounting.AccountingService.BookPayload;
import asso.gestion.accounting.AccountingService.BulkDeletePayload;
import asso.gestion.accounting.AccountingService.BulkPayload;
import asso.gestion.accounting.AccountingService.ClosePayload;
import asso.gestion.accounting.AccountingService.DepositPayload;
import asso.gestion.accounting.AccountingService.EntryPayload;
import asso.gestion.accounting.AccountingMergeService.MergePayload;
import asso.gestion.accounting.AccountingMergeService.MergePlan;
import asso.gestion.accounting.AccountingService.ExercisePayload;
import asso.gestion.accounting.AccountingService.ForecastPayload;
import asso.gestion.accounting.AccountingService.NamePayload;
import asso.gestion.accounting.AccountingService.OrderPayload;
import asso.gestion.accounting.AccountingService.Overview;
import asso.gestion.accounting.AccountingService.ReconciledPayload;
import asso.gestion.accounting.AccountingScopeService.ScopePayload;
import asso.gestion.attachment.AttachmentFiles;
import asso.gestion.security.ApiPaths;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Map;

/**
 * Comptabilité du bureau. Qui : bureau, lecture comprise (SecurityConfig), une fois qu'un administrateur la lui a
 * ouverte — les administrateurs toujours ({@link #gate}) ; rouvrir un exercice : administrateurs.
 * Chaque route s'adresse à une comptabilité ({@code ?bookId=}, absent : la principale) et rend tout l'écran de
 * l'exercice affiché ({@code ?exerciseId=}, absent : l'exercice en cours) ; ce qui est d'une autre comptabilité y est
 * introuvable (404).
 */
@RestController
@RequestMapping("/api/accounting")
public class AccountingController {

    private final AccountingService accounting;
    private final AccountingReceiptService receipts;
    private final AccountingExportService exports;
    private final AccountingScopeService scopes;
    private final AccountingModeService modes;
    private final AccountingMergeService merges;
    private final AccountingForecastService forecasts;

    public AccountingController(AccountingService accounting, AccountingReceiptService receipts, AccountingExportService exports,
                                AccountingScopeService scopes, AccountingModeService modes, AccountingMergeService merges,
                                AccountingForecastService forecasts) {
        this.accounting = accounting;
        this.receipts = receipts;
        this.exports = exports;
        this.scopes = scopes;
        this.modes = modes;
        this.merges = merges;
        this.forecasts = forecasts;
    }

    /**
     * Avant chaque route : tant qu'un administrateur ne l'a pas ouverte au bureau en affichant son onglet (elle est
     * fermée au départ, et dès que l'onglet est masqué sur ordinateur et sur smartphone), la comptabilité n'est tenue
     * que par les administrateurs. Ce refus, attendu, ne compte pas dans les « refus répétés » signalés aux
     * administrateurs (RefusalMonitorFilter) : un écran resté ouvert au moment où elle est refermée en produit.
     * Toute écriture demande en plus le droit de modifier la comptabilité (administrateur, ou compte désigné).
     */
    @ModelAttribute
    void gate(HttpServletRequest request) {
        try {
            accounting.requireAccess();
            // Le classeur d'export est un POST qui ne modifie rien : le bureau le télécharge
            boolean exporting = "POST".equals(request.getMethod()) && request.getRequestURI().endsWith("/api/accounting/export");
            if (!"GET".equals(request.getMethod()) && !exporting) {
                accounting.requireWrite();
            }
        } catch (ResponseStatusException e) {
            request.setAttribute(ApiPaths.EXPECTED_REFUSAL, Boolean.TRUE);
            throw new Disabled(e.getReason());
        }
    }

    /** Comptabilité fermée au bureau : le refus porte sa raison, que l'écran resté ouvert affiche avant de se fermer. */
    private static final class Disabled extends RuntimeException {
        Disabled(String reason) {
            super(reason);
        }
    }

    /** Seul le bureau arrive ici : un simple membre est refusé avant, par la règle d'accès. */
    @ExceptionHandler(Disabled.class)
    public ResponseEntity<Map<String, Object>> disabled(Disabled e) {
        return error(HttpStatus.FORBIDDEN, e.getMessage());
    }

    @GetMapping
    public Overview overview(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId) {
        return accounting.overview(bookId, exerciseId);
    }

    // ===== Comptabilités à part =====

    /** La réponse montre la comptabilité créée, vide. */
    @PostMapping("/books")
    public Overview createBook(@RequestBody(required = false) BookPayload payload) {
        return accounting.overview(accounting.createBook(payload), null);
    }

    @PutMapping("/books/{id}")
    public Overview updateBook(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId,
                               @PathVariable long id, @RequestBody(required = false) BookPayload payload) {
        accounting.updateBook(id, payload);
        return accounting.overview(bookId, exerciseId);
    }

    /** Supprimée alors qu'elle était affichée : la réponse montre la principale. */
    @DeleteMapping("/books/{id}")
    public Overview deleteBook(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId,
                               @PathVariable long id) {
        accounting.deleteBook(id);
        boolean shown = bookId != null && bookId == id;
        return accounting.overview(shown ? null : bookId, shown ? null : exerciseId);
    }

    /** Ce que ferait la réunion de cette comptabilité à part avec la principale, et ce qui l'empêche : rien n'est modifié. */
    @GetMapping("/books/{id}/merge")
    public MergePlan mergePlan(@PathVariable long id) {
        return merges.plan(id);
    }

    /** Réunit une comptabilité à part avec la principale ; la réponse montre la principale. */
    @PostMapping("/books/{id}/merge")
    public Overview merge(@PathVariable long id, @RequestBody(required = false) MergePayload payload) {
        merges.merge(id, payload);
        return accounting.overview(null, null);
    }

    /**
     * Comptes et natures de départ, pour qui trouve la comptabilité entièrement vide (un administrateur qui la prépare
     * avant de l'ouvrir au bureau) ; elle ne l'est plus : rien n'est ajouté.
     */
    @PostMapping("/defaults")
    public Overview defaults(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId) {
        accounting.requireKey();
        accounting.ensureDefaults(bookId);
        return accounting.overview(bookId, exerciseId);
    }

    // ===== Comptes =====

    @PostMapping("/accounts")
    public Overview createAccount(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @RequestBody AccountPayload payload) {
        accounting.createAccount(bookId, payload);
        return accounting.overview(bookId, exerciseId);
    }

    /** Glisser-déposer : nouvel ordre des comptes, en une seule action de l'Historique. */
    @PutMapping("/accounts/order")
    public Overview reorderAccounts(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @RequestBody OrderPayload payload) {
        accounting.reorderAccounts(bookId, payload == null ? null : payload.ids());
        return accounting.overview(bookId, exerciseId);
    }

    @PutMapping("/accounts/{id}")
    public Overview updateAccount(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @PathVariable long id,
                                  @RequestBody AccountPayload payload) {
        accounting.updateAccount(bookId, id, payload);
        return accounting.overview(bookId, exerciseId);
    }

    @DeleteMapping("/accounts/{id}")
    public Overview deleteAccount(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @PathVariable long id) {
        accounting.deleteAccount(bookId, id);
        return accounting.overview(bookId, exerciseId);
    }

    // ===== Natures =====

    @PostMapping("/categories")
    public Overview createCategory(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @RequestBody NamePayload payload) {
        accounting.createCategory(bookId, payload == null ? null : payload.name());
        return accounting.overview(bookId, exerciseId);
    }

    @PutMapping("/categories/order")
    public Overview reorderCategories(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @RequestBody OrderPayload payload) {
        accounting.reorderCategories(bookId, payload == null ? null : payload.ids());
        return accounting.overview(bookId, exerciseId);
    }

    @PutMapping("/categories/{id}")
    public Overview renameCategory(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @PathVariable long id,
                                   @RequestBody NamePayload payload) {
        accounting.renameCategory(bookId, id, payload == null ? null : payload.name());
        return accounting.overview(bookId, exerciseId);
    }

    @DeleteMapping("/categories/{id}")
    public Overview deleteCategory(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @PathVariable long id) {
        accounting.deleteCategory(bookId, id);
        return accounting.overview(bookId, exerciseId);
    }

    // ===== Rattachements ajoutés, solde suivi =====

    @PostMapping("/scopes")
    public Overview createScope(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @RequestBody NamePayload payload) {
        scopes.create(bookId, payload == null ? null : payload.name());
        return accounting.overview(bookId, exerciseId);
    }

    @PutMapping("/scopes/order")
    public Overview reorderScopes(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @RequestBody OrderPayload payload) {
        scopes.reorder(bookId, payload == null ? null : payload.ids());
        return accounting.overview(bookId, exerciseId);
    }

    /** « Section Gym » de la principale : suivi de son solde, solde de départ. */
    @PutMapping("/scopes/gym")
    public Overview updateGymScope(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId,
                                   @RequestBody(required = false) ScopePayload payload) {
        scopes.updateGym(bookId, payload);
        return accounting.overview(bookId, exerciseId);
    }

    @PutMapping("/scopes/{id}")
    public Overview updateScope(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @PathVariable long id,
                                @RequestBody(required = false) ScopePayload payload) {
        scopes.update(bookId, id, payload);
        return accounting.overview(bookId, exerciseId);
    }

    @DeleteMapping("/scopes/{id}")
    public Overview deleteScope(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @PathVariable long id) {
        scopes.delete(bookId, id);
        return accounting.overview(bookId, exerciseId);
    }

    // ===== Prévision des salaires du professeur de Gym =====

    /** Ajoute ou remplace un taux d'activité à compter de sa date d'effet. */
    @PutMapping("/gym-forecast")
    public Overview setGymForecast(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId,
                                   @RequestBody ForecastPayload payload) {
        forecasts.setRate(bookId, payload);
        return accounting.overview(bookId, exerciseId);
    }

    /** Supprime un taux daté ; les taux antérieurs restent applicables. */
    @DeleteMapping("/gym-forecast")
    public Overview deleteGymForecastRate(@RequestParam(required = false) Long bookId,
                                          @RequestParam(required = false) Long exerciseId,
                                          @RequestParam long activityId, @RequestParam LocalDate effectiveFrom) {
        forecasts.removeRate(bookId, activityId, effectiveFrom);
        return accounting.overview(bookId, exerciseId);
    }

    // ===== Modes de paiement ajoutés : communs à toutes les comptabilités =====

    @PostMapping("/payment-modes")
    public Overview createMode(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @RequestBody NamePayload payload) {
        modes.create(payload == null ? null : payload.name());
        return accounting.overview(bookId, exerciseId);
    }

    @PutMapping("/payment-modes/{id}")
    public Overview renameMode(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @PathVariable long id,
                               @RequestBody NamePayload payload) {
        modes.rename(id, payload == null ? null : payload.name());
        return accounting.overview(bookId, exerciseId);
    }

    @DeleteMapping("/payment-modes/{id}")
    public Overview deleteMode(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @PathVariable long id) {
        modes.delete(id);
        return accounting.overview(bookId, exerciseId);
    }

    // ===== Exercices : la réponse montre l'exercice concerné =====

    @PostMapping("/exercises")
    public Overview openExercise(@RequestParam(required = false) Long bookId, @RequestBody(required = false) ExercisePayload payload) {
        return accounting.overview(bookId, accounting.openExercise(bookId, payload));
    }

    @PutMapping("/exercises/{id}")
    public Overview updateExercise(@RequestParam(required = false) Long bookId, @PathVariable long id, @RequestBody ExercisePayload payload) {
        accounting.updateExercise(bookId, id, payload);
        return accounting.overview(bookId, id);
    }

    @PostMapping("/exercises/{id}/close")
    public Overview closeExercise(@RequestParam(required = false) Long bookId, @PathVariable long id,
                                  @RequestBody(required = false) ClosePayload payload) {
        accounting.closeExercise(bookId, id, payload);
        return accounting.overview(bookId, id);
    }

    /** Administrateurs seulement (règle de SecurityConfig, placée avant celle du bureau). */
    @PostMapping("/exercises/{id}/reopen")
    public Overview reopenExercise(@RequestParam(required = false) Long bookId, @PathVariable long id) {
        accounting.reopenExercise(bookId, id);
        return accounting.overview(bookId, id);
    }

    @DeleteMapping("/exercises/{id}")
    public Overview deleteExercise(@RequestParam(required = false) Long bookId, @PathVariable long id) {
        accounting.deleteExercise(bookId, id);
        return accounting.overview(bookId, null);
    }

    // ===== Écritures et remises de chèques =====

    @PostMapping("/entries")
    public Overview createEntry(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @RequestBody EntryPayload payload) {
        accounting.createEntry(bookId, payload);
        return accounting.overview(bookId, exerciseId);
    }

    /**
     * Plusieurs écritures d'un geste : ce qui les classe (rattachement, nature, mode de paiement, compte, état,
     * pointage). Tout ou rien ; le refus nomme l'écriture en cause.
     */
    @PutMapping("/entries/bulk")
    public Overview updateEntries(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId,
                                  @RequestBody(required = false) BulkPayload payload) {
        accounting.updateEntries(bookId, payload);
        return accounting.overview(bookId, exerciseId);
    }

    /** Suppression de plusieurs écritures, toutes ou aucune. Par POST : la liste est dans le corps de la demande. */
    @PostMapping("/entries/bulk-delete")
    public Overview deleteEntries(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId,
                                  @RequestBody(required = false) BulkDeletePayload payload) {
        accounting.deleteEntries(bookId, payload == null ? null : payload.ids());
        return accounting.overview(bookId, exerciseId);
    }

    @PutMapping("/entries/{id}")
    public Overview updateEntry(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId,
                                @PathVariable long id, @RequestBody EntryPayload payload) {
        accounting.updateEntry(bookId, id, payload);
        return accounting.overview(bookId, exerciseId);
    }

    /** Pointage : permis même dans un exercice clos. */
    @PutMapping("/entries/{id}/reconciled")
    public Overview setReconciled(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @PathVariable long id,
                                  @RequestBody ReconciledPayload payload) {
        accounting.setReconciled(bookId, id, payload == null ? null : payload.reconciled());
        return accounting.overview(bookId, exerciseId);
    }

    @DeleteMapping("/entries/{id}")
    public Overview deleteEntry(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @PathVariable long id) {
        accounting.deleteEntry(bookId, id);
        return accounting.overview(bookId, exerciseId);
    }

    @PostMapping("/deposits")
    public Overview deposit(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @RequestBody DepositPayload payload) {
        accounting.deposit(bookId, payload);
        return accounting.overview(bookId, exerciseId);
    }

    // ===== Justificatifs et export =====

    /**
     * Photo d'un ticket ou d'une facture, facture en PDF, ou document (Word, Excel, PowerPoint, OpenDocument, texte) —
     * 10 Mo, 5 par écriture : champ « file ».
     */
    @PostMapping(path = "/entries/{id}/attachments", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Overview addAttachment(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @PathVariable long id,
                                  @RequestParam("file") MultipartFile file) throws IOException {
        if (file.getSize() > AccountingReceiptService.MAX_BYTES) {
            throw new IllegalArgumentException(AttachmentFiles.TOO_BIG);
        }
        receipts.add(bookId, id, file.getBytes());
        return accounting.overview(bookId, exerciseId);
    }

    /** Fichier d'un justificatif, toujours en téléchargement : l'écran l'affiche lui-même (image) ou l'enregistre (PDF, document). */
    @GetMapping("/attachments/{id}/content")
    public ResponseEntity<byte[]> attachment(@PathVariable long id) {
        AccountingReceiptService.Receipt receipt = receipts.read(id);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(receipt.name(), StandardCharsets.UTF_8).build().toString())
                .contentType(MediaType.parseMediaType(receipt.contentType()))
                .body(receipt.bytes());
    }

    @DeleteMapping("/attachments/{id}")
    public Overview removeAttachment(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId, @PathVariable long id) {
        receipts.remove(bookId, id);
        return accounting.overview(bookId, exerciseId);
    }

    /**
     * Classeur Excel de l'exercice (Bilan, Journal) ; avec {@code all=true}, le classeur complet : toutes les
     * comptabilités et tous leurs exercices. Par POST : un lien ouvert par mégarde ne télécharge rien. Le même chemin
     * pour les deux : c'est lui que la lecture seule laisse passer (il ne modifie rien).
     */
    @PostMapping("/export")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) Long bookId, @RequestParam(required = false) Long exerciseId,
                                         @RequestParam(defaultValue = "false") boolean all) {
        AccountingExportService.Export export = all ? exports.exportAll() : exports.export(bookId, exerciseId);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + export.name() + "\"")
                .contentType(MediaType.parseMediaType(AccountingExportService.CONTENT_TYPE))
                .body(export.bytes());
    }

    /**
     * Échec du stockage des justificatifs. Jamais un 403 : il tient à SharePoint ou à l'accès de l'application, pas à
     * la personne, et les refus répétés alertent les administrateurs.
     */
    @ExceptionHandler(ReceiptStoreException.class)
    public ResponseEntity<Map<String, Object>> storeError(ReceiptStoreException e) {
        return switch (e.getReason()) {
            case DISABLED -> error(HttpStatus.CONFLICT, "Les justificatifs demandent une bibliothèque SharePoint, qui n'est pas configurée");
            case NOT_FOUND -> error(HttpStatus.NOT_FOUND, "Justificatif introuvable dans SharePoint");
            case UNAVAILABLE -> error(HttpStatus.BAD_GATEWAY, e.getMessage());
        };
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("message", message));
    }
}
