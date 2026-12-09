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
    public ResponseEntity<byte[]> export(@RequestParam(required = false) Long seasonId,
                                         @RequestParam(required = false) Long activityId) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\""
                        + exports.fileName(seasonId, activityId) + "\"")
                .contentType(MediaType.parseMediaType(GymExportService.CONTENT_TYPE))
                .body(exports.workbook(seasonId, activityId));
    }

    @GetMapping
    public Overview overview(@RequestParam(required = false) Long seasonId,
                             @RequestParam(required = false) Long activityId) {
        return gym.overview(seasonId, activityId);
    }

    @PostMapping("/participants")
    public Overview createParticipant(@RequestParam(required = false) Long activityId,
                                      @RequestBody ParticipantPayload payload) {
        return gym.createParticipant(activityId, payload);
    }

    @PutMapping("/participants/{id}")
    public Overview updateParticipant(@PathVariable long id, @RequestParam(required = false) Long activityId,
                                      @RequestBody ParticipantPayload payload) {
        return gym.updateParticipant(activityId, id, payload);
    }

    @DeleteMapping("/participants/{id}")
    public Overview deleteParticipant(@PathVariable long id, @RequestParam(required = false) Long activityId) {
        return gym.deleteParticipant(activityId, id);
    }

    @PostMapping("/participants/{id}/payments")
    public Overview addPayment(@PathVariable long id, @RequestParam(required = false) Long activityId,
                               @RequestBody PaymentPayload payload) {
        return gym.addPayment(activityId, id, payload);
    }

    @DeleteMapping("/payments/{id}")
    public Overview deletePayment(@PathVariable long id, @RequestParam(required = false) Long activityId) {
        return gym.deletePayment(activityId, id);
    }

    @PostMapping("/sessions")
    public Overview createSession(@RequestParam(required = false) Long activityId, @RequestBody SessionPayload payload) {
        return gym.createSession(activityId, payload);
    }

    @PostMapping("/sessions/series")
    public Overview createSessionSeries(@RequestParam(required = false) Long activityId,
                                        @RequestBody SessionSeriesPayload payload) {
        return gym.createSessionSeries(activityId, payload);
    }

    @PutMapping("/sessions/{id}")
    public Overview updateSession(@PathVariable long id, @RequestParam(required = false) Long activityId,
                                  @RequestBody SessionPayload payload) {
        return gym.updateSession(activityId, id, payload);
    }

    @DeleteMapping("/sessions/{id}")
    public Overview deleteSession(@PathVariable long id, @RequestParam(required = false) Long activityId) {
        return gym.deleteSession(activityId, id);
    }

    /** Import de la liste des participants (classeur Excel .xls / .xlsx ou fichier CSV). */
    @PostMapping("/import")
    public ImportResult importFile(@RequestParam("file") MultipartFile file,
                                   @RequestParam(required = false) Long seasonId,
                                   @RequestParam(required = false) Long activityId) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Aucun fichier reçu");
        }
        if (file.getSize() > MAX_IMPORT_BYTES) {
            throw new IllegalArgumentException("Fichier trop volumineux (2 Mo au maximum)");
        }
        return gym.importRows(activityId, seasonId, GymImportParser.parse(file.getOriginalFilename(), file.getBytes()));
    }
}
