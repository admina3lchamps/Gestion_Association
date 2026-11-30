package asso.gestion.sharepoint;

import asso.gestion.config.JsonValues;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import asso.gestion.config.GraphAppTokenProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.Function;

/**
 * Dossier des sauvegardes de l'application ({@code asso.backup.sharepoint-folder}, « Sauvegardes_Application » par défaut), placé
 * à la racine de la bibliothèque configurée et non sous le dossier racine des documents : ses fichiers contiennent des
 * mots de passe, ils ne doivent pas se trouver dans l'arborescence que les membres parcourent.
 * <p>
 * Seul accès à SharePoint fait <em>au nom de l'application</em> ({@link GraphAppTokenProvider}, permission d'application
 * Microsoft Graph sur les fichiers) et non d'un utilisateur connecté : une tâche planifiée n'a pas d'utilisateur.
 * {@link SharePointService} refuse ce dossier à toutes les opérations faites au nom d'un utilisateur. Les droits du
 * dossier dans SharePoint lui-même ne sont pas gérés ici : il doit y être réservé aux administrateurs.
 */
@Component
public class SharePointBackupFolder {

    private static final Logger log = LoggerFactory.getLogger(SharePointBackupFolder.class);

    private final SharePointService sharePoint;
    private final GraphFiles files;
    private final SharePointProperties properties;
    private final GraphAppTokenProvider tokens;
    private final ObjectMapper json;

    public SharePointBackupFolder(SharePointService sharePoint, GraphFiles files, SharePointProperties properties,
                                  GraphAppTokenProvider tokens, ObjectMapper json) {
        this.json = json;
        this.sharePoint = sharePoint;
        this.files = files;
        this.properties = properties;
        this.tokens = tokens;
    }

    /** Un site SharePoint est configuré. */
    public boolean enabled() {
        return properties.isEnabled();
    }

    public String name() {
        return sharePoint.reservedFolder();
    }

    /** Nom de la bibliothèque à la racine de laquelle se trouve le dossier. */
    public String library() {
        return properties.getLibrary();
    }

    /**
     * Dépose un fichier dans le dossier, créé s'il n'existe pas ; un fichier du même nom est remplacé (SharePoint en
     * garde les versions précédentes). Envoi simple jusqu'à 4 Mo, par session d'envoi au-delà.
     */
    public GraphFiles.FileRef put(String fileName, String contentType, byte[] content) {
        return asApplication(token -> {
            String folderId = files.ensureFolder(token, List.of(), () -> "root", List.of(name()));
            return files.upload(token, folderId, fileName, "replace", contentType, new ByteArrayInputStream(content), content.length);
        });
    }

    /**
     * Dépose un fichier dans un sous-dossier du dossier (créé au besoin, avec ses parents) ; un nom déjà pris est
     * numéroté par SharePoint. Pour ce que l'application range à l'abri des membres : justificatifs de la comptabilité.
     * La purge des sauvegardes ne regarde pas les sous-dossiers ({@link #files()}).
     */
    public GraphFiles.FileRef putUnder(List<String> folders, String fileName, String contentType, byte[] content) {
        List<String> path = SharePointService.concat(List.of(name()), folders);
        return asApplication(token -> {
            String folderId = files.ensureFolder(token, List.of(), () -> "root", path);
            return files.upload(token, folderId, fileName, "rename", contentType, new ByteArrayInputStream(content), content.length);
        });
    }

    /**
     * Copie vers {@code out} un fichier rangé sous ce sous-dossier du dossier ; un fichier qui n'y est pas — une
     * sauvegarde, un document des membres — est « introuvable », même désigné par son identifiant.
     */
    public void content(List<String> folders, String itemId, OutputStream out) {
        List<String> path = SharePointService.concat(List.of(name()), folders);
        asApplication(token -> {
            files.content(token, itemId, path, out);
            return null;
        });
    }

    /** Fichiers du dossier, sans ses sous-dossiers ; aucun si le dossier n'existe pas encore. */
    public List<GraphFiles.Entry> files() {
        return asApplication(token -> files.findFolder(token, List.of(name()))
                .map(id -> files.children(token, id).stream().filter(e -> !e.folder()).toList())
                .orElse(List.of()));
    }

    /** Envoie à la corbeille de SharePoint un fichier obtenu par {@link #files()}. */
    public void delete(GraphFiles.Entry file) {
        asApplication(token -> {
            files.delete(token, file.id());
            return null;
        });
    }

    /**
     * Permissions d'application portées par le jeton en mémoire (revendication « roles » du jeton de Microsoft, lue
     * sans vérification : simple diagnostic) ; null si le jeton n'est pas lisible ou n'a pas pu être obtenu.
     */
    public List<String> applicationRoles() {
        try {
            String[] parts = tokens.accessToken().split("\\.");
            if (parts.length != 3) {
                return null;
            }
            JsonNode roles = json.readTree(Base64.getUrlDecoder().decode(parts[1])).path("roles");
            if (!roles.isArray()) {
                return null;
            }
            List<String> names = new ArrayList<>();
            for (JsonNode role : roles) {
                if (role.isString() && JsonValues.text(role).matches("[A-Za-z0-9_.-]{1,60}") && names.size() < 30) {
                    names.add(JsonValues.text(role));
                }
            }
            return names;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Exécute une opération avec le jeton d'application. Refusé par Microsoft Graph (401, 403), le jeton en mémoire est
     * oublié et l'opération est tentée une seconde fois avec un jeton neuf : celui en mémoire, valable environ une
     * heure, a pu être délivré avant l'ajout de la permission sur les fichiers dans Entra ID, qu'il ne porte donc pas.
     */
    private <T> T asApplication(Function<String, T> operation) {
        String token = token();
        try {
            return operation.apply(token);
        } catch (SharePointException e) {
            if (e.getStatus() != HttpStatus.UNAUTHORIZED && e.getStatus() != HttpStatus.FORBIDDEN) {
                throw e;
            }
            tokens.forget();
            String fresh = token();
            if (fresh.equals(token)) {
                throw e;
            }
            log.info("Jeton d'application refusé par Microsoft Graph ({}) : nouvel essai avec un jeton neuf", e.getStatus().value());
            return operation.apply(fresh);
        }
    }

    /** Jeton d'application ; son absence devient une {@link SharePointException} (le détail reste dans le journal). */
    private String token() {
        try {
            return tokens.accessToken();
        } catch (GraphAppTokenProvider.NotConfiguredException e) {
            throw new SharePointException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Accès de l'application à Microsoft Graph non configuré (identifiant d'application ou certificat Entra ID manquant)");
        } catch (RuntimeException e) {
            log.warn("Jeton d'application Microsoft Graph non obtenu : {}", e instanceof OAuth2AuthorizationException oauth
                    ? oauth.getError().getErrorCode() : e.getClass().getSimpleName());
            throw new SharePointException(HttpStatus.UNAUTHORIZED,
                    "Jeton d'application Microsoft Graph non obtenu (certificat expiré ou inscription Entra ID modifiée ?)");
        }
    }
}
