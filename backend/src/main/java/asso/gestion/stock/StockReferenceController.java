package asso.gestion.stock;

import asso.gestion.stock.StockReferenceService.Kind;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/stocks")
public class StockReferenceController {
    private static final String KIND = "/{kind:locations|units}";

    public record Name(String name) {}
    public record Rename(String from, String to) {}

    private final StockReferenceService references;

    public StockReferenceController(StockReferenceService references) {
        this.references = references;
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

    @DeleteMapping("/locations")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteLocation(@RequestParam String name) {
        references.delete(Kind.LOCATIONS, name);
    }

    @DeleteMapping("/units")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteUnit(@RequestParam String name) {
        references.delete(Kind.UNITS, name);
    }
}
