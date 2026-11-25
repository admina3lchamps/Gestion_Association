package asso.gestion.settings;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Identité de l'association réglée dans Administration › Identité ({@link OrganizationSettingsService}) : toutes ces
 * routes, lecture du formulaire comprise, sont réservées aux administrateurs (SecurityConfig). L'identité en vigueur,
 * elle, est lue par tous les membres avec les réglages ({@code GET /api/settings}, champ {@code organization}).
 */
@RestController
@RequestMapping("/api/settings/organization")
public class OrganizationSettingsController {

    private final OrganizationSettingsService service;

    public OrganizationSettingsController(OrganizationSettingsService service) {
        this.service = service;
    }

    /** Réglages des administrateurs, valeurs de la configuration et numéro du logo. */
    @GetMapping
    public OrganizationSettingsService.Identity get() {
        return service.identity();
    }

    /** Textes : champ absent = inchangé, champ vide = retour à la configuration. */
    @PutMapping
    public OrganizationSettingsService.Result update(@RequestBody OrganizationSettingsService.Payload payload) {
        return service.update(payload);
    }

    /** Logo : image PNG ou JPEG de 1 Mo au plus. */
    @PostMapping("/logo")
    public OrganizationSettingsService.Result uploadLogo(@RequestParam("file") MultipartFile file) {
        return service.uploadLogo(file);
    }

    /** Retour au logo d'origine. */
    @DeleteMapping("/logo")
    public OrganizationSettingsService.Result removeLogo() {
        return service.removeLogo();
    }
}
