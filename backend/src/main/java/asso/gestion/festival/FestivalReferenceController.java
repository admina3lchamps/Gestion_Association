package asso.gestion.festival;

import asso.gestion.festival.FestivalReferenceService.Kind;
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

import java.util.List;

/**
 * Associations et rôles des participants de la fête ({@link FestivalReferenceService}) : lecture par les membres,
 * ajout, renommage et suppression par le bureau (règle générale /api/** de SecurityConfig). Introuvable (404) tant que
 * l'espace « Fête patronale » n'est pas activé, sauf aux administrateurs ({@link FestivalAccess}).
 */
@RestController
@RequestMapping("/api/festival")
public class FestivalReferenceController {
    private static final String KIND = "/{kind:organizations|roles}";

    public record Name(String name) {}
    public record Rename(String from, String to) {}

    private final FestivalAccess access;
    private final FestivalReferenceService references;

    public FestivalReferenceController(FestivalAccess access, FestivalReferenceService references) {
        this.access = access;
        this.references = references;
    }

    @ModelAttribute
    void requireOpen() {
        access.requireOpen();
    }

    @GetMapping(KIND)
    public List<String> list(@PathVariable String kind) {
        return references.list(Kind.fromPath(kind));
    }

    @PostMapping(KIND)
    public List<String> add(@PathVariable String kind, @RequestBody Name body) {
        return references.add(Kind.fromPath(kind), body.name());
    }

    @PutMapping(KIND + "/rename")
    public List<String> rename(@PathVariable String kind, @RequestBody Rename body) {
        return references.rename(Kind.fromPath(kind), body.from(), body.to());
    }

    @DeleteMapping(KIND)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String kind, @RequestParam String name) {
        references.delete(Kind.fromPath(kind), name);
    }
}
