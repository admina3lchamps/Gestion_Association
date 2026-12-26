package asso.gestion.signin;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

@RestController
@RequestMapping("/api/admin/sign-in-failures")
public class SignInFailureController {

    public record Selection(List<Long> ids) {}
    public record Deletion(long deleted) {}

    private final SignInFailureService failures;

    public SignInFailureController(SignInFailureService failures) {
        this.failures = failures;
    }

    @GetMapping
    public List<SignInFailureService.Row> journal() {
        return failures.journal();
    }

    @PostMapping("/delete")
    public Deletion delete(@RequestBody Selection selection) {
        return new Deletion(failures.delete(selection.ids()));
    }

    @PostMapping("/export")
    public ResponseEntity<byte[]> export(@RequestBody Selection selection) {
        String name = "connexions-echouees-" + LocalDate.now(ZoneId.of("Europe/Paris")) + ".xlsx";
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(failures.export(selection.ids()));
    }
}
