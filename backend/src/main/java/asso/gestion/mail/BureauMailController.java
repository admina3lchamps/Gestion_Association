package asso.gestion.mail;

import asso.gestion.config.Organization;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClientException;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;

/** Messages › Envoyer un e-mail à tous les membres : bureau uniquement (SecurityConfig). */
@RestController
@RequestMapping("/api/messages/email")
public class BureauMailController {

    private final BureauMailService mails;
    private final Organization organization;

    public BureauMailController(BureauMailService mails, Organization organization) {
        this.mails = mails;
        this.organization = organization;
    }

    /** Nombre de destinataires et membres sans adresse personnelle (affichés avant l'envoi). */
    @GetMapping("/recipients")
    public BureauMailService.Recipients recipients() {
        return mails.recipients();
    }

    /** Envoi (formulaire multipart : objet, texte (mis en forme si html=true), fichiers de l'appareil et identifiants de fichiers SharePoint). */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public BureauMailService.SendResult send(@RequestParam String subject, @RequestParam String body,
                                             @RequestParam(name = "html", defaultValue = "false") boolean html,
                                             @RequestParam(name = "files", required = false) List<MultipartFile> files,
                                             @RequestParam(name = "sharePointIds", required = false) List<String> sharePointIds) {
        return mails.send(subject, body, html, files, sharePointIds);
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> mailError(IllegalStateException e) {
        return ResponseEntity.status(502).body(Map.of("message", "Envoi impossible : " + e.getMessage()));
    }

    @ExceptionHandler(RestClientException.class)
    public ResponseEntity<Map<String, Object>> graphError(RestClientException e) {
        return ResponseEntity.status(502).body(Map.of("message",
                "Envoi refusé par Microsoft 365 (boîte " + organization.mailSender() + " et permission Mail.Send à vérifier)"));
    }
}
