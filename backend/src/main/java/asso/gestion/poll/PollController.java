package asso.gestion.poll;

import asso.gestion.mail.BureauMailService;
import asso.gestion.poll.PollService.CreatePollPayload;
import asso.gestion.poll.PollService.PollDto;
import asso.gestion.poll.PollService.PollEmailPayload;
import asso.gestion.poll.PollService.PollEmailResult;
import asso.gestion.poll.PollService.StatusPayload;
import asso.gestion.poll.PollService.UpdatePollPayload;
import asso.gestion.poll.PollService.VotePayload;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/polls")
public class PollController {

    private final PollService pollService;

    public PollController(PollService pollService) {
        this.pollService = pollService;
    }

    @GetMapping
    public List<PollDto> list(@org.springframework.web.bind.annotation.RequestParam(required = false) Long seasonId) {
        return pollService.listAll(seasonId);
    }

    @PostMapping
    public PollDto create(@org.springframework.web.bind.annotation.RequestParam(required = false) Long seasonId,
                          @RequestBody CreatePollPayload payload) {
        return pollService.create(seasonId, payload);
    }

    @PutMapping("/{id}")
    public PollDto update(@PathVariable long id, @RequestBody UpdatePollPayload payload) {
        return pollService.update(id, payload);
    }

    @PostMapping("/{id}/vote")
    public PollDto vote(@PathVariable long id, @RequestBody VotePayload payload) {
        return pollService.vote(id, payload);
    }

    @PutMapping("/{id}/status")
    public PollDto updateStatus(@PathVariable long id, @RequestBody StatusPayload payload) {
        return pollService.updateStatus(id, payload);
    }

    @GetMapping("/email-recipients")
    public BureauMailService.Recipients emailRecipients() {
        return pollService.emailRecipients();
    }

    @PostMapping("/{id}/email")
    public PollEmailResult sendEmail(@PathVariable long id,
                                     @RequestBody(required = false) PollEmailPayload payload) {
        return pollService.sendEmail(id, payload);
    }

    /** Mail de test à soi-même, avant l'envoi à tous. Qui : bureau et administrateurs. */
    @PostMapping("/{id}/email/test")
    public PollService.PollEmailTestResult sendTestEmail(@PathVariable long id,
                                                         @RequestBody(required = false) PollEmailPayload payload) {
        return pollService.sendTestEmail(id, payload);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable long id) {
        pollService.delete(id);
        return ResponseEntity.noContent().build();
    }
}
