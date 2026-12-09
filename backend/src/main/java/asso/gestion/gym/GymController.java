package asso.gestion.gym;

import asso.gestion.gym.GymService.ImportResult;
import asso.gestion.gym.GymService.Overview;
import asso.gestion.gym.GymService.ParticipantPayload;
import asso.gestion.gym.GymService.PaymentPayload;
import asso.gestion.gym.GymService.SessionPayload;
import asso.gestion.gym.GymService.SessionSeriesPayload;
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
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;

/**
 * API de l'onglet « Gym » (bureau et administrateurs uniquement, lecture comprise : SecurityConfig, {@code /api/gym/**}).
 * Chaque écriture renvoie l'onglet complet de la saison ({@link Overview}).
 */
@RestController
@RequestMapping("/api/gym")
public class GymController {

    /** Taille maximale du fichier importé (une liste de participants pèse quelques dizaines de ko). */
    private static final long MAX_IMPORT_BYTES = 2 * 1024 * 1024;

    private final GymService gym;
    private final GymExportService exports;
    private final GymActivityService activities;

    public GymController(GymService gym, GymExportService exports, GymActivityService activities) {
        this.gym = gym;
        this.exports = exports;
        this.activities = activities;
    }

    @GetMapping("/activities")
    public List<GymActivityService.ActivityDto> activities() {
        return activities.list();
    }

    @PostMapping("/activities")
    public GymActivityService.ActivityDto createActivity(@RequestBody GymActivityService.ActivityPayload payload) {
        return activities.create(payload);
    }

    @PutMapping("/activities/{id}")
    public GymActivityService.ActivityDto updateActivity(@PathVariable long id,
                                                          @RequestBody GymActivityService.ActivityPayload payload) {
        return activities.update(id, payload);
    }

    @DeleteMapping("/activities/{id}")
    public ResponseEntity<Void> deleteActivity(@PathVariable long id) {
        activities.delete(id);
        return ResponseEntity.noContent().build();
    }

    /** Export Excel de la saison (participants, paiements, séances), téléchargé sur l'appareil. */
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) Long seasonId) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + exports.fileName(seasonId) + "\"")
                .contentType(MediaType.parseMediaType(GymExportService.CONTENT_TYPE))
                .body(exports.workbook(seasonId));
    }

    @GetMapping
    public Overview overview(@RequestParam(required = false) Long seasonId) {
        return gym.overview(seasonId);
    }

    @PostMapping("/participants")
    public Overview createParticipant(@RequestBody ParticipantPayload payload) {
        return gym.createParticipant(payload);
    }

    @PutMapping("/participants/{id}")
    public Overview updateParticipant(@PathVariable long id, @RequestBody ParticipantPayload payload) {
        return gym.updateParticipant(id, payload);
    }

    @DeleteMapping("/participants/{id}")
    public Overview deleteParticipant(@PathVariable long id) {
        return gym.deleteParticipant(id);
    }

    @PostMapping("/participants/{id}/payments")
    public Overview addPayment(@PathVariable long id, @RequestBody PaymentPayload payload) {
        return gym.addPayment(id, payload);
    }

    @DeleteMapping("/payments/{id}")
    public Overview deletePayment(@PathVariable long id) {
        return gym.deletePayment(id);
    }

    @PostMapping("/sessions")
    public Overview createSession(@RequestBody SessionPayload payload) {
        return gym.createSession(payload);
    }

    @PostMapping("/sessions/series")
    public Overview createSessionSeries(@RequestBody SessionSeriesPayload payload) {
        return gym.createSessionSeries(payload);
    }

    @PutMapping("/sessions/{id}")
    public Overview updateSession(@PathVariable long id, @RequestBody SessionPayload payload) {
        return gym.updateSession(id, payload);
    }

    @DeleteMapping("/sessions/{id}")
    public Overview deleteSession(@PathVariable long id) {
        return gym.deleteSession(id);
    }

    /** Import de la liste des participants (classeur Excel .xls / .xlsx ou fichier CSV). */
    @PostMapping("/import")
    public ImportResult importFile(@RequestParam("file") MultipartFile file,
                                   @RequestParam(required = false) Long seasonId) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Aucun fichier reçu");
        }
        if (file.getSize() > MAX_IMPORT_BYTES) {
            throw new IllegalArgumentException("Fichier trop volumineux (2 Mo au maximum)");
        }
        return gym.importRows(seasonId, GymImportParser.parse(file.getOriginalFilename(), file.getBytes()));
    }
}
