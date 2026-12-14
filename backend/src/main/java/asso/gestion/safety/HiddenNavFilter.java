package asso.gestion.safety;

import asso.gestion.security.ApiPaths;
import asso.gestion.config.JsonValues;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import asso.gestion.security.CurrentUserService;
import asso.gestion.settings.SettingsService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Une rubrique masquée par un administrateur (Administration › Accès et affichage) sur ordinateur <b>et</b> sur
 * smartphone refuse aussi les écritures par l'API, sauf aux administrateurs : masquer n'est pas qu'un affichage. Masquée
 * sur un seul appareil, elle reste utilisable sur l'autre : le serveur l'accepte. Les lectures restent permises (certaines données
 * servent à d'autres écrans).
 * <p>
 * Seules les rubriques dont les routes ne servent à aucun autre écran sont concernées ({@link #ROUTES}) : « À faire » et
 * les Présences se modifient aussi depuis l'accueil et les fiches, la messagerie a son propre réglage, et la
 * comptabilité applique elle-même une règle plus stricte (onglet masqué sur les deux appareils : fermée au bureau,
 * lecture comprise — {@code SettingsService.accountingEnabled}). Exception :
 * Documents masqué laisse passer le fichier joint « depuis l'appareil » de la messagerie et des comptes rendus, qui
 * se dépose par les routes de Documents ({@link #SHARED_FOLDERS}). Fermer le bandeau du compte rendu épinglé reste
 * permis : c'est un choix d'affichage personnel, pas une modification des comptes rendus.
 */
@Component
public class HiddenNavFilter extends OncePerRequestFilter {

    private static final Set<String> READ_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    /** Sous-rubrique masquée → préfixes des routes qui lui sont propres. */
    static final Map<String, List<String>> ROUTES = Map.ofEntries(
            Map.entry("comms:polls", List.of("/api/polls")),
            Map.entry("resources:stocks", List.of("/api/stocks")),
            Map.entry("resources:notes", List.of("/api/notes")),
            Map.entry("resources:admin", List.of("/api/admin-accounts", "/api/admin-categories")),
            Map.entry("resources:cr", List.of("/api/cr-links")),
            Map.entry("resources:docs", List.of("/api/sharepoint")),
            Map.entry("comms:photos", List.of("/api/photos")),
            Map.entry("bureau:gym", List.of("/api/gym")),
            Map.entry("bureau:email", List.of("/api/messages/email")),
            Map.entry("festival:participants",
                    List.of("/api/festival/participants", "/api/festival/organizations", "/api/festival/roles")),
            Map.entry("festival:stocks", List.of("/api/festival/stocks")),
            Map.entry("festival:administrative", List.of("/api/festival/administrative")));

    /**
     * Dossier de la racine de la bibliothèque où un autre écran que Documents dépose ses fichiers → sous-rubrique de cet
     * écran. Mêmes noms que dans l'interface (chat-page.component.ts, cr.service.ts).
     */
    static final Map<String, String> SHARED_FOLDERS = Map.of("Messagerie", "comms:chat", "Comptes rendus", "resources:cr");

    private static final String FOLDERS = "/api/sharepoint/folders";
    private static final String UPLOAD = "/api/sharepoint/upload";
    /** Fermer le bandeau du compte rendu épinglé : un choix d'affichage personnel, comme un message lu, jamais refusé. */
    private static final String CR_BANNER_DISMISS = "/api/cr-links/pinned/\\d+/dismiss";
    /** Taille au-delà de laquelle le corps d'une création de dossier n'est pas lu : la demande est refusée. */
    private static final int FOLDER_BODY_MAX = 1024;

    private final SettingsService settings;
    private final CurrentUserService currentUser;
    private final ObjectMapper json;

    public HiddenNavFilter(SettingsService settings, CurrentUserService currentUser, ObjectMapper json) {
        this.settings = settings;
        this.currentUser = currentUser;
        this.json = json;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = ApiPaths.of(request);
        if (path.startsWith("/api/") && !READ_METHODS.contains(request.getMethod()) && masked(path)
                && !currentUser.current().admin()) {
            HttpServletRequest shared = sharedUpload(request, path);
            if (shared != null) {
                chain.doFilter(shared, response);
                return;
            }
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding("UTF-8");
            response.getWriter().write("{\"message\":\"Rubrique masquée par un administrateur : action indisponible\"}");
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean masked(String path) {
        if (path.matches(CR_BANNER_DISMISS)) {
            return false;
        }
        boolean concerned = ROUTES.values().stream().flatMap(List::stream).anyMatch(prefix -> under(path, prefix));
        if (!concerned) {
            return false;
        }
        // Masquée sur ordinateur et sur smartphone : la rubrique n'est plus proposée nulle part
        List<String> mobile = settings.hiddenNavMobile();
        return settings.hiddenNav().stream().filter(mobile::contains)
                .anyMatch(key -> ROUTES.getOrDefault(key, List.of()).stream().anyMatch(prefix -> under(path, prefix)));
    }

    private static boolean under(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }

    /**
     * Documents masqué : les deux appels d'un fichier joint « depuis l'appareil » (création du dossier à la racine, puis
     * dépôt dans ce dossier) ne sont pas des écritures de l'onglet Documents tant que l'écran qui les fait est proposé.
     * Rend la requête à poursuivre, réduite à ce qui a été vérifié ici, ou null : la demande reste refusée.
     */
    private HttpServletRequest sharedUpload(HttpServletRequest request, String path) throws IOException {
        if (!"POST".equals(request.getMethod()) || !(path.equals(UPLOAD) || path.equals(FOLDERS))) {
            return null;
        }
        String folder = queryPath(request);
        if (path.equals(UPLOAD)) {
            return sharedFolderInUse(folder) ? new CheckedRequest(request, folder, null) : null;
        }
        if (!"".equals(folder)) {
            return null;
        }
        byte[] body = request.getInputStream().readNBytes(FOLDER_BODY_MAX + 1);
        String name = body.length > FOLDER_BODY_MAX ? null : folderName(body);
        return sharedFolderInUse(name) ? new CheckedRequest(request, "", json.writeValueAsBytes(Map.of("name", name))) : null;
    }

    /** Dossier de l'un des écrans de {@link #SHARED_FOLDERS}, affiché sur un appareil au moins et ouvert à ce compte. */
    private boolean sharedFolderInUse(String folder) {
        String key = folder == null ? null : SHARED_FOLDERS.get(folder);
        if (key == null || (settings.hiddenNav().contains(key) && settings.hiddenNavMobile().contains(key))) {
            return false;
        }
        // Messagerie : son réglage ; comptes rendus : ajoutés par le bureau
        return key.equals("comms:chat") ? settings.chatEnabled() : currentUser.current().bureau();
    }

    /**
     * Paramètre « path » lu dans l'adresse seule (request.getParameter lirait ici tout le fichier envoyé) : chaîne vide
     * s'il est absent, null s'il est donné plusieurs fois.
     */
    private static String queryPath(HttpServletRequest request) {
        String query = request.getQueryString();
        List<String> values = query == null ? null
                : UriComponentsBuilder.newInstance().query(query).build().getQueryParams().get("path");
        if (values == null || values.isEmpty()) {
            return "";
        }
        try {
            return values.size() > 1 || values.get(0) == null ? null : UriUtils.decode(values.get(0), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Nom demandé par {"name": …}, null si le corps n'est pas cet objet JSON. */
    private String folderName(byte[] body) {
        try {
            JsonNode name = json.readTree(body).get("name");
            return name != null && name.isString() ? JsonValues.text(name) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Requête poursuivie avec ce que le filtre a vérifié et rien d'autre : le dossier (un champ « path » du formulaire ne
     * le remplace pas) et, pour la création du dossier, le corps déjà lu.
     */
    private static final class CheckedRequest extends HttpServletRequestWrapper {

        private final String path;
        private final byte[] body;

        CheckedRequest(HttpServletRequest request, String path, byte[] body) {
            super(request);
            this.path = path;
            this.body = body;
        }

        @Override
        public String getParameter(String name) {
            return "path".equals(name) ? path : super.getParameter(name);
        }

        @Override
        public String[] getParameterValues(String name) {
            return "path".equals(name) ? new String[]{path} : super.getParameterValues(name);
        }

        @Override
        public Map<String, String[]> getParameterMap() {
            Map<String, String[]> all = new HashMap<>(super.getParameterMap());
            all.put("path", new String[]{path});
            return all;
        }

        @Override
        public int getContentLength() {
            return body == null ? super.getContentLength() : body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body == null ? super.getContentLengthLong() : body.length;
        }

        @Override
        public BufferedReader getReader() throws IOException {
            return body == null ? super.getReader() : new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (body == null) {
                return super.getInputStream();
            }
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override
                public int read() {
                    return in.read();
                }

                @Override
                public boolean isFinished() {
                    return in.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new UnsupportedOperationException();
                }
            };
        }
    }
}
