package asso.gestion.festival;

import asso.gestion.festival.FestivalService.Edition;
import asso.gestion.festival.FestivalService.Participant;
import asso.gestion.security.CurrentUserService;
import org.springframework.http.HttpStatus;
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

/**
 * Participants de la fête ; le stock ({@link FestivalStockController}), l'Administratif
 * ({@link FestivalAdminController}) et les associations et rôles ({@link FestivalReferenceController}) ont leurs
 * contrôleurs. Introuvable (404) tant que l'espace « Fête patronale » n'est pas activé, sauf aux administrateurs
 * ({@link FestivalAccess}).
 */
@RestController
@RequestMapping("/api/festival")
public class FestivalController {
    private final FestivalAccess access;
    private final CurrentUserService currentUser;
    private final FestivalService festival;

    public FestivalController(FestivalAccess access, CurrentUserService currentUser, FestivalService festival) {
        this.access = access;
        this.currentUser = currentUser;
        this.festival = festival;
    }

    @ModelAttribute
    void requireOpen() {
        access.requireOpen();
    }

    @GetMapping("/participants")
    public Edition participants(@RequestParam(required = false) Long seasonId) {
        return festival.edition(seasonId, currentUser.current().bureau());
    }

    @PostMapping("/participants")
    public Participant addParticipant(@RequestParam(required = false) Long seasonId, @RequestBody Participant body) {
        return festival.saveParticipant(seasonId, null, body);
    }

    @PutMapping("/participants/{id}")
    public Participant updateParticipant(@RequestParam(required = false) Long seasonId, @PathVariable long id,
                                         @RequestBody Participant body) {
        return festival.saveParticipant(seasonId, id, body);
    }

    @DeleteMapping("/participants/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteParticipant(@RequestParam(required = false) Long seasonId, @PathVariable long id) {
        festival.deleteParticipant(seasonId, id);
    }
}
