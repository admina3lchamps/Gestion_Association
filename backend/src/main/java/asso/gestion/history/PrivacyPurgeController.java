package asso.gestion.history;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Administration : examiner les anciennes fiches, puis confirmer uniquement celles qui ont été choisies. */
@RestController
@RequestMapping("/api/admin/privacy-purge")
public class PrivacyPurgeController {

    public record Selection(List<String> tokens, boolean confirm) {}
    public record Result(int purged) {}

    private final PrivacyPurgeService service;

    public PrivacyPurgeController(PrivacyPurgeService service) {
        this.service = service;
    }

    @GetMapping
    public List<PrivacyPurgeService.Proposal> preview() {
        return service.preview();
    }

    @PostMapping
    public Result purge(@RequestBody Selection selection) {
        return new Result(service.purge(selection.tokens(), selection.confirm()));
    }
}
