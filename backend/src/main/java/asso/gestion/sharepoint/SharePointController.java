package asso.gestion.sharepoint;

import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/**
 * Documents SharePoint (dossier configuré par asso.sharepoint.*), consultés et alimentés au nom de l'utilisateur connecté :
 * lecture par tous les membres de l'association, envoi de fichiers et création de dossiers également (voir SecurityConfig),
 * dans la limite des droits de chacun dans SharePoint.
 * Les erreurs SharePoint ({@link SharePointException}) sont renvoyées avec leur statut et un message en français.
 */
@RestController
@RequestMapping("/api/sharepoint")
public class SharePointController {

    public record FolderRequest(String name) {}

    private final SharePointService sharePoint;

    public SharePointController(SharePointService sharePoint) {
        this.sharePoint = sharePoint;
    }

    @GetMapping("/config")
    public SharePointService.Config config() {
        return sharePoint.config();
    }

    /** Contenu d'un dossier ({@code path} relatif au dossier racine, vide = racine). */
    @GetMapping("/items")
    public SharePointService.Listing items(@RequestParam(defaultValue = "") String path) {
        return sharePoint.list(path);
    }

    @GetMapping("/search")
    public SharePointService.SearchResult search(@RequestParam(defaultValue = "") String q) {
        return sharePoint.search(q);
    }

    /** Adresse d'ouverture d'un document SharePoint (onglet CR) ; {@code webUrl} null si le lien n'est pas résolu. */
    @GetMapping("/resolve")
    public Map<String, String> resolve(@RequestParam(defaultValue = "") String url) {
        Map<String, String> result = new java.util.HashMap<>();
        result.put("webUrl", sharePoint.resolveLink(url));
        return result;
    }

    @PostMapping("/upload")
    public SharePointService.Item upload(@RequestParam(defaultValue = "") String path, @RequestParam("file") MultipartFile file) {
        return sharePoint.upload(path, file);
    }

    @PostMapping("/folders")
    public SharePointService.Item createFolder(@RequestParam(defaultValue = "") String path, @RequestBody FolderRequest request) {
        return sharePoint.createFolder(path, request == null ? null : request.name());
    }
}
