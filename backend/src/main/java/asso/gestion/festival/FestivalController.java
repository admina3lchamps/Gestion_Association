package asso.gestion.festival;

import asso.gestion.festival.FestivalService.Administrative;
import asso.gestion.festival.FestivalService.Edition;
import asso.gestion.festival.FestivalService.Participant;
import asso.gestion.security.CurrentUserService;
import asso.gestion.settings.SettingsService;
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
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/** Participants et fiches administratives de la fête ; le stock a son contrôleur ({@link FestivalStockController}). */
@RestController
@RequestMapping("/api/festival")
public class FestivalController {
    private final SettingsService settings;
    private final CurrentUserService currentUser;
    private final FestivalService festival;

    public FestivalController(SettingsService settings, CurrentUserService currentUser, FestivalService festival) {
        this.settings = settings;
        this.currentUser = currentUser;
        this.festival = festival;
    }

    @ModelAttribute
    void requireEnabled() {
        if (!settings.festivalEnabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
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

    @GetMapping("/administrative")
    public List<Administrative> administrative() {
        return festival.administrativeEntries();
    }

    @PostMapping("/administrative")
    public Administrative addAdministrative(@RequestBody Administrative payload) {
        return festival.saveAdministrative(null, payload);
    }

    @PutMapping("/administrative/{id}")
    public Administrative updateAdministrative(@PathVariable long id, @RequestBody Administrative payload) {
        return festival.saveAdministrative(id, payload);
    }

    @DeleteMapping("/administrative/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteAdministrative(@PathVariable long id) {
        festival.deleteAdministrative(id);
    }
}
