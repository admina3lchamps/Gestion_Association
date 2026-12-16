package asso.gestion.favorite;

import asso.gestion.model.PlanningTask;
import asso.gestion.model.TaskStatus;
import asso.gestion.repository.PlanningTaskRepository;
import asso.gestion.security.CurrentUserService;
import asso.gestion.service.SeasonService;
import asso.gestion.settings.SettingsService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Favoris personnels (table {@code favorites} : compte, type, identifiant de l'élément). Voir {@code package-info}.
 *
 * <p>Pas de clé étrangère (huit tables d'éléments) : toute lecture joint la table de l'élément, si bien qu'un favori
 * dont l'élément a été supprimé n'est jamais rendu et ne fait rien échouer. Sa ligne reste en base : un élément
 * restauré depuis l'Historique (même identifiant) retrouve son étoile. Les lignes sans élément sont retirées après un
 * import de sauvegarde ({@link #purgeOrphans}), seul moment où les compteurs d'identifiants sont recalés et où un
 * identifiant pourrait être redonné à un autre élément.
 */
@Service
public class FavoriteService {

    private static final String NO_TEXT = "CAST(NULL AS VARCHAR(10))";
    private static final String NO_DATE = "CAST(NULL AS DATE)";

    /**
     * Types d'éléments, dans l'ordre du bloc de l'Accueil. Tous sont lisibles par tout membre ; ce qui est rendu d'un
     * élément (libellé, précision, date, état) ne dépasse pas ce que son écran montre à un membre. Les textes SQL sont
     * des constantes de ce fichier.
     *
     * @param id      identifiant stable du type (adresse, colonne {@code kind})
     * @param table   table de l'élément (alias {@code x} dans les expressions)
     * @param nav     onglet de l'élément quand il a ses propres routes ({@code HiddenNavFilter}) : masqué sur les deux
     *                appareils, le type ne sort plus par les favoris ; {@code null} : jamais masqué (tâches, événements
     *                et « À faire » se lisent aussi depuis l'Accueil et les fiches)
     * @param joins   jointures utiles au libellé
     * @param season  colonne de la saison de l'élément (absente = saison en cours), ou {@code null} : sans saison
     */
    enum Kind {
        TASK("task", "planning_tasks", null, "JOIN association_events e ON e.id = x.event_id",
                "x.description", "e.name", NO_DATE, "CASE WHEN x.status = 'Fait' THEN TRUE ELSE FALSE END", "e.season_id"),
        EVENT("event", "association_events", null, "", "x.name", NO_TEXT, "x.datej", "FALSE", "x.season_id"),
        TODO("todo", "todo_items", null, "LEFT JOIN association_events e ON e.id = x.event_id",
                "x.title", "e.name", "x.due_date", "x.done", null),
        ADMIN("admin", "admin_accounts", "resources:admin", "LEFT JOIN admin_categories c ON c.id = x.category_id",
                "x.name", "c.name", NO_DATE, "FALSE", null),
        NOTE("note", "note_pages", "resources:notes", "JOIN note_sections s ON s.id = x.section_id",
                "x.title", "s.name", NO_DATE, "FALSE", null),
        MINUTES("minutes", "cr_links", "resources:cr", "", "x.title", NO_TEXT, "x.meeting_date", "FALSE", "x.season_id"),
        STOCK("stock", "stock_items", "resources:stocks", "",
                "x.name", "CAST(x.quantity AS VARCHAR(20)) || ' ' || x.unit", NO_DATE, "FALSE", null),
        POLL("poll", "polls", "comms:polls", "", "x.title", NO_TEXT, NO_DATE, "x.closed", "x.season_id");

        final String id;
        final String table;
        final String nav;
        final String joins;
        final String label;
        final String sub;
        final String date;
        final String done;
        final String season;

        Kind(String id, String table, String nav, String joins, String label, String sub, String date, String done, String season) {
            this.id = id;
            this.table = table;
            this.nav = nav;
            this.joins = joins;
            this.label = label;
            this.sub = sub;
            this.date = date;
            this.done = done;
            this.season = season;
        }

        static Kind of(String id, String error) {
            return Arrays.stream(values()).filter(k -> k.id.equals(id)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException(error));
        }
    }

    /**
     * Ligne du bloc « Favoris ».
     *
     * @param sub  précision courte : événement de la tâche ou de l'élément « À faire », catégorie, section, quantité
     * @param date échéance de la tâche ou de l'élément « À faire », date de l'événement ou de la réunion
     * @param done      tâche ou élément fait, sondage clos
     * @param cancelled tâche annulée (« Annulé ») : ni faite, ni à faire — jamais en retard à l'écran
     */
    public record Item(String kind, long id, String label, String sub, LocalDate date, boolean done, boolean cancelled) {}

    /**
     * @param keys  tous les favoris du compte, par type (toutes saisons) : remplit les étoiles des écrans
     * @param items le bloc de l'Accueil : favoris de la saison en cours, par type puis du plus récent au plus ancien
     */
    public record Favorites(Map<String, List<Long>> keys, List<Item> items) {}

    private final JdbcTemplate jdbc;
    private final CurrentUserService currentUser;
    private final SettingsService settings;
    private final SeasonService seasons;
    private final PlanningTaskRepository tasks;

    public FavoriteService(JdbcTemplate jdbc, CurrentUserService currentUser, SettingsService settings, SeasonService seasons,
                           PlanningTaskRepository tasks) {
        this.jdbc = jdbc;
        this.currentUser = currentUser;
        this.settings = settings;
        this.seasons = seasons;
        this.tasks = tasks;
    }

    /**
     * Compte dont les favoris sont lus et écrits : celui de la personne connectée, même quand un administrateur
     * affiche la vue d'un rôle. En « Vue comme une personne », aucun : les favoris de la personne regardée ne sont
     * pas montrés (comme ceux de la galerie photos).
     */
    private String owner() {
        return currentUser.viewAs() != null ? null : currentUser.current().username().toLowerCase(Locale.ROOT);
    }

    /** Type dont l'onglet est masqué sur ordinateur et sur smartphone (Accès et affichage), sauf pour les administrateurs. */
    private boolean masked(Kind kind) {
        return kind.nav != null && !currentUser.current().admin()
                && settings.hiddenNav().contains(kind.nav) && settings.hiddenNavMobile().contains(kind.nav);
    }

    /** Même catalogue que les favoris, sans consulter les étoiles d'une personne ni lire le contenu des fiches. */
    public record LinkTarget(long id, String label, String sub, Long seasonId) {}

    /** Choix dans la saison affichée, ou résolution d'un lien précis dans sa saison d'origine. */
    @Transactional(readOnly = true)
    public List<LinkTarget> linkTargets(String type, Long seasonId, Long id) {
        Kind kind = Kind.of(type, "Type de lien interne inconnu");
        if (masked(kind)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Rubrique masquée");
        }
        List<Object> args = new ArrayList<>();
        Long current = kind.season == null ? null : seasons.resolve(null).getId();
        String season = kind.season == null ? "CAST(NULL AS BIGINT)" : "COALESCE(" + kind.season + ", ?)";
        if (kind.season != null) args.add(current);
        String sql = "SELECT x.id, " + kind.label + " AS item_label, " + kind.sub + ", " + season
                + " FROM " + kind.table + " x " + kind.joins;
        if (id != null) {
            sql += " WHERE x.id = ?";
            args.add(id);
        } else if (kind.season != null) {
            sql += " WHERE " + season + " = ?";
            args.add(current);
            args.add(seasonId == null ? current : seasonId);
        }
        return jdbc.query(sql + " ORDER BY item_label, x.id", (rs, n) -> new LinkTarget(rs.getLong(1),
                rs.getString(2), rs.getString(3), rs.getObject(4, Long.class)), args.toArray());
    }

    /** Favoris du compte : clés de toutes les saisons, lignes de la saison en cours. */
    @Transactional(readOnly = true)
    public Favorites list() {
        String user = owner();
        Map<String, List<Long>> keys = new LinkedHashMap<>();
        List<Item> items = new ArrayList<>();
        if (user == null) {
            return new Favorites(keys, items);
        }
        long season = seasons.resolve(null).getId();
        for (Kind kind : Kind.values()) {
            List<Long> ids = jdbc.queryForList("SELECT f.item_id FROM favorites f JOIN " + kind.table + " x ON x.id = f.item_id "
                    + "WHERE f.username = ? AND f.kind = ? ORDER BY f.item_id", Long.class, user, kind.id);
            if (ids.isEmpty()) {
                continue;
            }
            keys.put(kind.id, ids);
            if (!masked(kind)) {
                items.addAll(rows(kind, user, season));
            }
        }
        return new Favorites(keys, items);
    }

    private List<Item> rows(Kind kind, String user, long season) {
        List<Object> args = new ArrayList<>(List.of(user, kind.id));
        String sql = "SELECT f.item_id, " + kind.label + " AS item_label, " + kind.sub + " AS item_sub, " + kind.date + " AS item_date, "
                + kind.done + " AS item_done FROM favorites f JOIN " + kind.table + " x ON x.id = f.item_id " + kind.joins
                + " WHERE f.username = ? AND f.kind = ?";
        if (kind.season != null) {
            sql += " AND COALESCE(" + kind.season + ", ?) = ?";
            args.add(season);
            args.add(season);
        }
        List<Item> rows = jdbc.query(sql + " ORDER BY f.created_at DESC, f.item_id DESC", (rs, n) -> {
            Date day = rs.getDate("item_date");
            return new Item(kind.id, rs.getLong("item_id"), rs.getString("item_label"), rs.getString("item_sub"),
                    day == null ? null : day.toLocalDate(), rs.getBoolean("item_done"), false);
        }, args.toArray());
        if (kind != Kind.TASK || rows.isEmpty()) {
            return rows;
        }
        // Échéance d'une tâche : calculée (date de l'événement et décalage, ou date fixe), comme dans le planning
        Map<Long, LocalDate> dates = new LinkedHashMap<>();
        Set<Long> cancelled = new HashSet<>();
        for (PlanningTask task : tasks.findAllById(rows.stream().map(Item::id).toList())) {
            dates.put(task.getId(), task.getCalculatedTaskDate());
            if (TaskStatus.isCancelled(task.getStatus())) {
                cancelled.add(task.getId());
            }
        }
        return rows.stream().map(i -> new Item(i.kind(), i.id(), i.label(), i.sub(), dates.get(i.id()), i.done(),
                cancelled.contains(i.id()))).toList();
    }

    /**
     * Pose ou retire l'étoile de la personne connectée. Poser demande que l'élément existe et que son onglet soit
     * proposé ; retirer est toujours permis. Ni Historique, ni refus sur une saison terminée : préférence personnelle.
     */
    public void set(String kindId, long id, boolean favorite) {
        Kind kind = Kind.of(kindId, "Type de favori inconnu");
        String user = owner();
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Favoris indisponibles en « Vue comme »");
        }
        if (!favorite) {
            jdbc.update("DELETE FROM favorites WHERE username = ? AND kind = ? AND item_id = ?", user, kind.id, id);
            return;
        }
        if (masked(kind)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Rubrique masquée");
        }
        if (jdbc.queryForObject("SELECT COUNT(*) FROM " + kind.table + " WHERE id = ?", Integer.class, id) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Élément introuvable");
        }
        jdbc.update("INSERT INTO favorites (username, kind, item_id, created_at) SELECT ?, ?, ?, ? FROM (VALUES (1)) AS one(x) "
                + "WHERE NOT EXISTS (SELECT 1 FROM favorites WHERE username = ? AND kind = ? AND item_id = ?)",
                user, kind.id, id, Timestamp.valueOf(LocalDateTime.now(ZoneId.of("Europe/Paris"))), user, kind.id, id);
    }

    /**
     * Retire les favoris dont l'élément n'existe pas (ou dont le type est inconnu). Appelé après un import de
     * sauvegarde : les compteurs d'identifiants y sont recalés, un identifiant libre pourrait être redonné.
     */
    public static void purgeOrphans(JdbcTemplate jdbc) {
        for (Kind kind : Kind.values()) {
            jdbc.update("DELETE FROM favorites WHERE kind = ? AND item_id NOT IN (SELECT id FROM " + kind.table + ")", kind.id);
        }
        jdbc.update("DELETE FROM favorites WHERE kind NOT IN ("
                + Arrays.stream(Kind.values()).map(k -> "'" + k.id + "'").collect(Collectors.joining(", ")) + ")");
    }
}
