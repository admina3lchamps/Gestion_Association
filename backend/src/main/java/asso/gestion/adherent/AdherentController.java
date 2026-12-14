package asso.gestion.adherent;

import asso.gestion.history.ChangeLogService;
import asso.gestion.lock.EditLock.Type;
import asso.gestion.lock.EditLockService;
import asso.gestion.member.MemberIdentity;
import asso.gestion.security.AvatarController;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import asso.gestion.service.SeasonService;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Onglet « Adhérents » : adhérents de l'association et cotisation annuelle, par saison (table {@code adherents}).
 * <p>
 * Droits :
 * <ul>
 *   <li>lecture ({@code GET}) par tous les membres (règle {@code GET /api/**} de SecurityConfig). Les données
 *       personnelles ne sont renvoyées qu'au bureau et aux administrateurs : pour les autres membres, {@code email},
 *       {@code phone}, {@code feePaidAt}, {@code feeAmount}, {@code comment} et {@code updatedBy} valent {@code null}
 *       (seuls les noms, le statut — adhérent, membre, bureau et sa fonction — et le fait que la cotisation soit
 *       payée ou non sont visibles) ;</li>
 *   <li>ajout, modification, suppression et changement de cotisation par le bureau et les administrateurs
 *       (règle générale {@code /api/**} de SecurityConfig).</li>
 * </ul>
 * Les écritures sont enregistrées dans l'Historique (libellés « Adhérents : … »), refusées sur une saison terminée
 * (409) et sur une ligne en cours d'édition par quelqu'un d'autre (verrou de type « adherent », 409).
 * <p>
 * Pas de service ni d'entité JPA : accès direct à la table par JdbcTemplate (fonction simple).
 */
@RestController
@RequestMapping("/api/adherents")
public class AdherentController {

    /**
     * Adhérent tel que renvoyé par l'API (champs personnels à {@code null} pour les membres hors bureau).
     *
     * @param feePaid   cotisation de la saison payée
     * @param feePaidAt date du paiement (null si non payée)
     * @param feeAmount montant payé en euros (facultatif)
     * @param role      statut : ADHERENT (simple adhérent), MEMBRE (membre actif) ou BUREAU (membre du bureau)
     * @param bureauFunction fonction au bureau (« Président·e », « Trésorier·e »…), uniquement pour BUREAU
     * @param avatarKey clé de l'image de profil du compte dont l'identifiant ou l'adresse personnelle est l'adresse de
     *                  l'adhérent (un seul compte, avec une image) ; bureau et administrateurs seulement, comme l'adresse
     * @param personId  personne du seul membre de la saison qui porte exactement les prénom et nom de l'adhérent
     */
    public record AdherentDto(Long id, Long seasonId, String lastName, String firstName, String email, String phone,
                              Boolean feePaid, LocalDate feePaidAt, BigDecimal feeAmount, String comment,
                              Integer displayOrder, LocalDateTime updatedAt, String updatedBy,
                              String role, String bureauFunction, String avatarKey, Long personId) {

        AdherentDto withPerson(String key, Long person) {
            return new AdherentDto(id, seasonId, lastName, firstName, email, phone, feePaid, feePaidAt, feeAmount, comment,
                    displayOrder, updatedAt, updatedBy, role, bureauFunction, key, person);
        }
    }

    /**
     * Saisie d'un adhérent. {@code seasonId} : création uniquement (saison en cours par défaut). Cotisation payée
     * sans date : date du jour ; non payée : la date est effacée. Statut absent : ADHERENT ; la fonction au bureau
     * n'est gardée que pour le statut BUREAU.
     */
    public record AdherentPayload(Long seasonId, String lastName, String firstName, String email, String phone,
                                  Boolean feePaid, LocalDate feePaidAt, BigDecimal feeAmount, String comment,
                                  Integer displayOrder, String role, String bureauFunction) {}

    /** Statuts possibles d'un adhérent (colonne role). */
    public static final List<String> ROLES = List.of("ADHERENT", "MEMBRE", "BUREAU");

    /** Changement rapide de la cotisation (case à cocher de la liste). */
    public record FeePayload(Boolean paid) {}

    /** Longueurs maximales (colonnes de la table adherents). */
    private static final int MAX_NAME_LENGTH = 100;
    private static final int MAX_FUNCTION_LENGTH = 100;
    private static final int MAX_EMAIL_LENGTH = 320;
    private static final int MAX_PHONE_LENGTH = 40;
    private static final int MAX_COMMENT_LENGTH = 2000;
    /** Montant maximal (colonne NUMERIC(8,2)). */
    private static final BigDecimal MAX_FEE = new BigDecimal("999999.99");
    /** Format d'adresse email volontairement simple : « quelquechose@domaine.extension », sans espace. */
    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    private static final String SELECT = "SELECT id, season_id, last_name, first_name, email, phone, fee_paid, "
            + "fee_paid_at, fee_amount, comment, display_order, updated_at, updated_by, role, bureau_function FROM adherents";

    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final CurrentUserService currentUser;
    private final SeasonService seasons;
    private final EditLockService locks;

    public AdherentController(JdbcTemplate jdbc, ChangeLogService changeLog, CurrentUserService currentUser,
                              SeasonService seasons, EditLockService locks) {
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.currentUser = currentUser;
        this.seasons = seasons;
        this.locks = locks;
    }

    /** Adhérents de la saison demandée (saison en cours par défaut), par nom puis prénom. */
    @GetMapping
    public List<AdherentDto> list(@RequestParam(required = false) Long seasonId) {
        long season = seasons.resolve(seasonId).getId();
        boolean full = canSeePersonalData();
        return withPersons(jdbc.query(SELECT + " WHERE season_id = ? ORDER BY LOWER(last_name), LOWER(first_name), id",
                (rs, i) -> map(rs), season), full).stream().map(a -> hide(a, full)).toList();
    }

    @PostMapping
    public AdherentDto create(@RequestBody AdherentPayload payload) {
        AdherentPayload p = validate(payload);
        long season = seasons.resolve(p.seasonId()).getId();
        seasons.requireEditable(season);
        String author = currentUser.current().displayName();
        Long id = changeLog.record("Adhérents : ajout de « " + fullName(p.lastName(), p.firstName()) + " »",
                () -> insert(season, p, author));
        return withPerson(get(id));
    }

    /** Import d'un fichier (CSV lu par l'application) : lignes à ajouter ou à mettre à jour. */
    public record ImportPayload(Long seasonId, List<AdherentPayload> adherents) {}

    /** Résultat de l'import : adhérents ajoutés et mis à jour. */
    public record ImportResult(int created, int updated) {}

    /** Nombre maximal de lignes importées en une fois. */
    private static final int MAX_IMPORT_ROWS = 2000;

    /**
     * Import (bureau) : chaque ligne est rapprochée d'un adhérent de la saison par nom et prénom (sans tenir compte des
     * majuscules). Adhérent trouvé : mis à jour avec les valeurs du fichier (une colonne vide ou absente ne remplace pas
     * la valeur existante ; cotisation : « non » dans le fichier la remet à non payée) ; sinon ajouté. Toutes les lignes sont vérifiées avant d'écrire quoi que ce soit
     * (erreur avec le numéro de ligne) ; l'import forme une seule modification dans l'Historique (annulable d'un coup).
     */
    @PostMapping("/import")
    public ImportResult importAdherents(@RequestBody ImportPayload payload) {
        if (payload == null || payload.adherents() == null || payload.adherents().isEmpty()) {
            throw new IllegalArgumentException("Aucun adhérent à importer");
        }
        if (payload.adherents().size() > MAX_IMPORT_ROWS) {
            throw new IllegalArgumentException("Fichier trop long : " + MAX_IMPORT_ROWS + " adhérents au maximum");
        }
        long season = seasons.resolve(payload.seasonId()).getId();
        seasons.requireEditable(season);
        List<AdherentPayload> rows = new java.util.ArrayList<>();
        // Cotisation telle qu'écrite dans le fichier, avant validation : null = colonne absente ou vide
        List<AdherentPayload> raw = payload.adherents();
        for (int i = 0; i < payload.adherents().size(); i++) {
            try {
                rows.add(validate(payload.adherents().get(i)));
            } catch (IllegalArgumentException e) {
                // Ligne 1 = en-tête du fichier : les adhérents commencent ligne 2
                throw new IllegalArgumentException("Ligne " + (i + 2) + " : " + e.getMessage());
            }
        }
        String author = currentUser.current().displayName();
        int[] counts = new int[2];
        changeLog.record("Adhérents : import de " + rows.size() + " adhérent(s)", () -> {
            for (int row = 0; row < rows.size(); row++) {
                AdherentPayload p = rows.get(row);
                AdherentDto current = jdbc.query(SELECT + " WHERE season_id = ? AND LOWER(last_name) = LOWER(?) "
                                + "AND LOWER(COALESCE(first_name, '')) = LOWER(?) ORDER BY id",
                        (rs, i) -> map(rs), season, p.lastName(), p.firstName() == null ? "" : p.firstName())
                        .stream().findFirst().orElse(null);
                Long existing = current == null ? null : current.id();
                if (existing == null) {
                    insert(season, p, author);
                    counts[0]++;
                } else {
                    // Statut : colonne vide dans le fichier → statut et fonction actuels conservés
                    boolean keepRole = p.role() == null;
                    // Cotisation : colonne absente → inchangée ; « oui » sans date pour un adhérent déjà à jour →
                    // la date de paiement d'origine est conservée (et non remplacée par la date du jour)
                    boolean keepFee = raw.get(row).feePaid() == null;
                    boolean paid = keepFee ? Boolean.TRUE.equals(current.feePaid()) : p.feePaid();
                    LocalDate paidAt = keepFee ? current.feePaidAt()
                            : paid && raw.get(row).feePaidAt() == null && current.feePaidAt() != null ? current.feePaidAt()
                            : p.feePaidAt();
                    jdbc.update("UPDATE adherents SET email = COALESCE(?, email), phone = COALESCE(?, phone), fee_paid = ?, "
                                    + "fee_paid_at = ?, fee_amount = COALESCE(?, fee_amount), comment = COALESCE(?, comment), "
                                    + "role = COALESCE(?, role), bureau_function = CASE WHEN ? THEN bureau_function ELSE ? END, "
                                    + "updated_at = ?, updated_by = ? WHERE id = ?",
                            p.email(), p.phone(), paid, sqlDate(paidAt), p.feeAmount(), p.comment(),
                            p.role(), keepRole, p.bureauFunction(), now(), author, existing);
                    counts[1]++;
                }
            }
        });
        return new ImportResult(counts[0], counts[1]);
    }

    /** Insère un adhérent et renvoie son identifiant. */
    private Long insert(long season, AdherentPayload p, String author) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO adherents (season_id, last_name, first_name, "
                    + "email, phone, fee_paid, fee_paid_at, fee_amount, comment, display_order, created_at, "
                    + "updated_at, updated_by, role, bureau_function) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[]{"id"});
            ps.setLong(1, season);
            ps.setString(2, p.lastName());
            ps.setString(3, p.firstName());
            ps.setString(4, p.email());
            ps.setString(5, p.phone());
            ps.setBoolean(6, p.feePaid());
            ps.setObject(7, sqlDate(p.feePaidAt()), Types.DATE);
            ps.setObject(8, p.feeAmount(), Types.NUMERIC);
            ps.setString(9, p.comment());
            ps.setObject(10, p.displayOrder(), Types.INTEGER);
            Timestamp now = now();
            ps.setTimestamp(11, now);
            ps.setTimestamp(12, now);
            ps.setString(13, author);
            ps.setString(14, p.role() == null ? "ADHERENT" : p.role());
            ps.setString(15, p.bureauFunction());
            return ps;
        }, keys);
        return keys.getKeyList().get(0).entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase("id"))
                .map(e -> ((Number) e.getValue()).longValue())
                .findFirst().orElseThrow();
    }

    /** Modification complète (la saison ne change pas). */
    @PutMapping("/{id}")
    public AdherentDto update(@PathVariable Long id, @RequestBody AdherentPayload payload) {
        AdherentPayload p = validate(payload);
        AdherentDto before = checkWritable(id);
        changeLog.record("Adhérents : modification de « " + fullName(before.lastName(), before.firstName()) + " »",
                () -> jdbc.update("UPDATE adherents SET last_name = ?, first_name = ?, email = ?, phone = ?, fee_paid = ?, "
                                + "fee_paid_at = ?, fee_amount = ?, comment = ?, display_order = ?, role = ?, "
                                + "bureau_function = ?, updated_at = ?, updated_by = ? WHERE id = ?",
                        p.lastName(), p.firstName(), p.email(), p.phone(), p.feePaid(), sqlDate(p.feePaidAt()),
                        p.feeAmount(), p.comment(), p.displayOrder(), p.role() == null ? "ADHERENT" : p.role(),
                        p.bureauFunction(), now(), currentUser.current().displayName(), id));
        return withPerson(get(id));
    }

    /** Cotisation payée (date du jour) ou non payée (date effacée), sans toucher aux autres champs. */
    @PutMapping("/{id}/fee")
    public AdherentDto setFee(@PathVariable Long id, @RequestBody FeePayload payload) {
        if (payload == null || payload.paid() == null) {
            throw new IllegalArgumentException("Indiquez si la cotisation est payée");
        }
        boolean paid = payload.paid();
        AdherentDto before = checkWritable(id);
        if (Boolean.valueOf(paid).equals(before.feePaid())) {
            return withPerson(before);
        }
        changeLog.record("Adhérents : cotisation de « " + fullName(before.lastName(), before.firstName()) + " » "
                        + (paid ? "payée" : "non payée"),
                () -> jdbc.update("UPDATE adherents SET fee_paid = ?, fee_paid_at = ?, updated_at = ?, updated_by = ? WHERE id = ?",
                        paid, paid ? sqlDate(today()) : null, now(), currentUser.current().displayName(), id));
        return withPerson(get(id));
    }

    /** {@code member} : la personne fait partie du bureau ; {@code function} : sa fonction (« Président·e »…). */
    public record BureauPayload(Boolean member, String function) {}

    /**
     * Ancien statut « Bureau » et fonction de la fiche, réglés par les administrateurs (règle d'accès de
     * SecurityConfig) : ajout avec une fonction, changement de fonction, ou retrait (la personne redevient « membre
     * actif »). Conservé pour les écrans d'avant : la composition du bureau et le droit de modifier la comptabilité
     * sont portés par les membres ({@code member.MemberAdminController}), et cette route ne les change pas. Sans
     * effet sur les droits dans l'application, qui viennent des groupes Microsoft 365. Les autres champs de la fiche
     * sont inchangés.
     */
    @PutMapping("/{id}/bureau")
    public AdherentDto setBureau(@PathVariable Long id, @RequestBody BureauPayload payload) {
        if (payload == null || payload.member() == null) {
            throw new IllegalArgumentException("Indiquez si la personne fait partie du bureau");
        }
        boolean member = payload.member();
        String function = member ? checkLength(clean(payload.function()), MAX_FUNCTION_LENGTH, "Fonction au bureau") : null;
        AdherentDto before = checkWritable(id);
        boolean wasMember = "BUREAU".equals(before.role());
        if (member == wasMember && java.util.Objects.equals(function, before.bureauFunction())) {
            return withPerson(before);
        }
        String role = member ? "BUREAU" : wasMember ? "MEMBRE" : before.role();
        String name = fullName(before.lastName(), before.firstName());
        String label = !member ? "Bureau : retrait de « " + name + " »"
                : wasMember ? "Bureau : fonction de « " + name + " »" : "Bureau : ajout de « " + name + " »";
        changeLog.record(label, () -> jdbc.update("UPDATE adherents SET role = ?, bureau_function = ?, updated_at = ?, updated_by = ? WHERE id = ?",
                role, function, now(), currentUser.current().displayName(), id));
        return withPerson(get(id));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        AdherentDto before = checkWritable(id);
        changeLog.record("Adhérents : suppression de « " + fullName(before.lastName(), before.firstName()) + " »",
                () -> jdbc.update("DELETE FROM adherents WHERE id = ?", id));
        return ResponseEntity.noContent().build();
    }

    // ------------------------------------------------------------------------------------------------

    /** Adhérent existant, dans une saison modifiable et non verrouillé par quelqu'un d'autre. */
    private AdherentDto checkWritable(Long id) {
        AdherentDto adherent = get(id);
        seasons.requireEditable(adherent.seasonId());
        locks.checkNotLockedByOther(Type.ADHERENT, id);
        return adherent;
    }

    /** Adhérent complet (appelé uniquement par les écritures, réservées au bureau). */
    private AdherentDto get(Long id) {
        return jdbc.query(SELECT + " WHERE id = ?", (rs, i) -> map(rs), id).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Adhérent introuvable : " + id));
    }

    private static AdherentDto map(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp updated = rs.getTimestamp("updated_at");
        int order = rs.getInt("display_order");
        Integer displayOrder = rs.wasNull() ? null : order;
        return new AdherentDto(rs.getLong("id"), rs.getLong("season_id"), rs.getString("last_name"),
                rs.getString("first_name"), rs.getString("email"), rs.getString("phone"), rs.getBoolean("fee_paid"),
                rs.getObject("fee_paid_at", LocalDate.class), rs.getBigDecimal("fee_amount"), rs.getString("comment"),
                displayOrder, updated == null ? null : updated.toLocalDateTime(), rs.getString("updated_by"),
                rs.getString("role"), rs.getString("bureau_function"), null, null);
    }

    /** Membres hors bureau : seuls les noms, le statut, la cotisation payée ou non (et l'ordre) sont renvoyés. */
    private static AdherentDto hide(AdherentDto a, boolean full) {
        if (full) {
            return a;
        }
        return new AdherentDto(a.id(), a.seasonId(), a.lastName(), a.firstName(), null, null, a.feePaid(), null, null, null,
                a.displayOrder(), a.updatedAt(), null, a.role(), a.bureauFunction(), null, a.personId());
    }

    /** Réponse d'une écriture (bureau) : avec son image de profil. */
    private AdherentDto withPerson(AdherentDto adherent) {
        return withPersons(List.of(adherent), true).get(0);
    }

    /**
     * Image de profil des adhérents, trouvée par le serveur sans rien montrer de plus :
     * <ul>
     *   <li>{@code avatarKey} : le compte (non retiré, avec une image) dont l'identifiant ou l'adresse personnelle est
     *       exactement l'adresse de l'adhérent, sans tenir compte de la casse ; deux comptes : aucun. Tiré de l'adresse,
     *       il n'est calculé que pour qui voit l'adresse ({@code full}) ;</li>
     *   <li>{@code personId} : le seul membre de l'association de la saison de l'adhérent qui porte exactement ses
     *       prénom et nom, dans un ordre ou l'autre (« Prénom Nom », « Nom Prénom » ; casse et espaces ignorés) ; deux :
     *       aucun. À défaut, pour un adhérent au statut Membre seulement (les membres du planning portent le plus
     *       souvent leur prénom seul) : le membre nommé par son prénom seul ou suivi de l'initiale de son nom
     *       (« Clarisse », « Clarisse D », « Clarisse D. »), si aucun autre adhérent de la saison, quel que soit son
     *       statut, ne peut porter ce nom. L'image est alors celle du compte relié à ce membre par un administrateur
     *       (annuaire des images).</li>
     * </ul>
     */
    private List<AdherentDto> withPersons(List<AdherentDto> adherents, boolean full) {
        if (adherents.isEmpty()) {
            return adherents;
        }
        Map<String, String> accounts = new HashMap<>();
        Set<String> sharedAddresses = new HashSet<>();
        if (full) {
            jdbc.query("SELECT username, external_email FROM app_users WHERE avatar IS NOT NULL AND hidden = FALSE", rs -> {
                String username = rs.getString("username").strip().toLowerCase(Locale.ROOT);
                for (String address : new String[] {username, rs.getString("external_email")}) {
                    String key = address == null ? "" : address.strip().toLowerCase(Locale.ROOT);
                    if (!key.isEmpty() && accounts.containsKey(key) && !accounts.get(key).equals(username)) {
                        sharedAddresses.add(key);
                    }
                    if (!key.isEmpty()) {
                        accounts.put(key, username);
                    }
                }
            });
            accounts.keySet().removeAll(sharedAddresses);
        }
        Map<String, Long> persons = new HashMap<>();
        Set<String> sharedNames = new HashSet<>();
        List<Long> seasonIds = adherents.stream().map(AdherentDto::seasonId).distinct().toList();
        jdbc.query("SELECT m.season_id, m.name, " + MemberIdentity.PERSON + " AS person FROM members m WHERE m.category = 'MEMBRE' "
                + "AND m.season_id IN (" + String.join(",", java.util.Collections.nCopies(seasonIds.size(), "?")) + ")", rs -> {
            String key = rs.getLong("season_id") + "|" + nameKey(rs.getString("name"));
            long person = rs.getLong("person");
            if (persons.containsKey(key) && persons.get(key) != person) {
                sharedNames.add(key);
            }
            persons.put(key, person);
        }, seasonIds.toArray());
        persons.keySet().removeAll(sharedNames);
        // Noms de membre que chaque adhérent de ces saisons pourrait porter : un nom abrégé (prénom seul…) que deux
        // adhérents pourraient porter ne désigne personne
        Map<String, Integer> claims = new HashMap<>();
        jdbc.query("SELECT season_id, first_name, last_name FROM adherents WHERE season_id IN ("
                + String.join(",", java.util.Collections.nCopies(seasonIds.size(), "?")) + ")", rs -> {
            long season = rs.getLong("season_id");
            Set<String> keys = new HashSet<>(exactNames(season, rs.getString("first_name"), rs.getString("last_name")));
            keys.addAll(shortNames(season, rs.getString("first_name"), rs.getString("last_name")));
            keys.forEach(key -> claims.merge(key, 1, Integer::sum));
        }, seasonIds.toArray());
        return adherents.stream().map(a -> {
            String address = a.email() == null ? "" : a.email().strip().toLowerCase(Locale.ROOT);
            String username = address.isEmpty() ? null : accounts.get(address);
            return a.withPerson(AvatarController.keyOf(username), personOf(a, persons, sharedNames, claims));
        }).toList();
    }

    /** Personne du membre qui désigne l'adhérent sans ambiguïté (règles de {@link #withPersons}) ; null : aucune. */
    private static Long personOf(AdherentDto a, Map<String, Long> persons, Set<String> sharedNames,
                                 Map<String, Integer> claims) {
        Set<Long> exact = new HashSet<>();
        for (String key : exactNames(a.seasonId(), a.firstName(), a.lastName())) {
            if (sharedNames.contains(key)) {
                return null;
            }
            if (persons.containsKey(key)) {
                exact.add(persons.get(key));
            }
        }
        if (!exact.isEmpty()) {
            return exact.size() == 1 ? exact.iterator().next() : null;
        }
        if (!"MEMBRE".equals(a.role()) && !"BUREAU".equals(a.role())) {
            return null;
        }
        Set<Long> found = new HashSet<>();
        for (String key : shortNames(a.seasonId(), a.firstName(), a.lastName())) {
            if (persons.containsKey(key) && claims.getOrDefault(key, 0) == 1) {
                found.add(persons.get(key));
            }
        }
        return found.size() == 1 ? found.iterator().next() : null;
    }

    /** Noms complets d'un adhérent, clés de la saison : « Prénom Nom » et « Nom Prénom ». */
    private static List<String> exactNames(long season, String firstName, String lastName) {
        String first = firstName == null ? "" : firstName;
        String last = lastName == null ? "" : lastName;
        return List.of(season + "|" + nameKey(first + " " + last), season + "|" + nameKey(last + " " + first));
    }

    /** Noms abrégés d'un adhérent, clés de la saison : prénom seul, suivi de l'initiale du nom, avec ou sans point. */
    private static List<String> shortNames(long season, String firstName, String lastName) {
        String first = nameKey(firstName);
        String last = nameKey(lastName);
        if (first.isEmpty()) {
            return List.of();
        }
        if (last.isEmpty()) {
            return List.of(season + "|" + first);
        }
        String initial = last.substring(0, last.offsetByCodePoints(0, 1));
        return List.of(season + "|" + first, season + "|" + first + " " + initial, season + "|" + first + " " + initial + ".");
    }

    /** Clé de comparaison d'un nom : minuscules, espaces réduits. */
    private static String nameKey(String name) {
        return name == null ? "" : name.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    /**
     * Nom ou prénom avec une majuscule au début de chaque partie, le reste en minuscules : « DUPONT » → « Dupont »,
     * « pierre-yves » → « Pierre-Yves », « de la fontaine » → « De La Fontaine », « o'neil » → « O'Neil ».
     * Également appliquée aux noms déjà enregistrés par la migration V20 (db.migration.V20__Adherents_name_case).
     */
    public static String capitalizeName(String name) {
        if (name == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder(name.length());
        boolean startOfPart = true;
        for (int i = 0; i < name.length(); ) {
            int cp = name.codePointAt(i);
            sb.appendCodePoint(startOfPart ? Character.toTitleCase(cp) : Character.toLowerCase(cp));
            startOfPart = !Character.isLetterOrDigit(cp);
            i += Character.charCount(cp);
        }
        return sb.toString();
    }

    private boolean canSeePersonalData() {
        CurrentUser user = currentUser.current();
        return user.bureau() || user.admin();
    }

    /** Saisie vérifiée et nettoyée (espaces retirés, champs vides → null, date de paiement cohérente). */
    private static AdherentPayload validate(AdherentPayload p) {
        if (p == null) {
            throw new IllegalArgumentException("Données manquantes");
        }
        String lastName = capitalizeName(clean(p.lastName()));
        if (lastName == null) {
            throw new IllegalArgumentException("Le nom est obligatoire");
        }
        checkLength(lastName, MAX_NAME_LENGTH, "Nom");
        String firstName = checkLength(capitalizeName(clean(p.firstName())), MAX_NAME_LENGTH, "Prénom");
        String email = checkLength(clean(p.email()), MAX_EMAIL_LENGTH, "Email");
        if (email != null && !EMAIL.matcher(email).matches()) {
            throw new IllegalArgumentException("Adresse email invalide : " + email);
        }
        String phone = checkLength(clean(p.phone()), MAX_PHONE_LENGTH, "Téléphone");
        String comment = checkLength(clean(p.comment()), MAX_COMMENT_LENGTH, "Commentaire");
        BigDecimal amount = p.feeAmount();
        if (amount != null) {
            if (amount.signum() < 0 || amount.compareTo(MAX_FEE) > 0) {
                throw new IllegalArgumentException("Montant de la cotisation invalide (entre 0 et " + MAX_FEE + " €)");
            }
            try {
                amount = amount.setScale(2, RoundingMode.UNNECESSARY);
            } catch (ArithmeticException e) {
                throw new IllegalArgumentException("Montant de la cotisation : 2 décimales au maximum");
            }
        }
        boolean paid = Boolean.TRUE.equals(p.feePaid());
        LocalDate paidAt = paid ? (p.feePaidAt() == null ? today() : p.feePaidAt()) : null;
        // Statut : null reste null (création : ADHERENT ; import : statut actuel conservé)
        String role = clean(p.role()) == null ? null : clean(p.role()).toUpperCase(java.util.Locale.ROOT);
        if (role != null && !ROLES.contains(role)) {
            throw new IllegalArgumentException("Statut inconnu : " + p.role() + " (ADHERENT, MEMBRE ou BUREAU)");
        }
        String function = "BUREAU".equals(role)
                ? checkLength(clean(p.bureauFunction()), MAX_FUNCTION_LENGTH, "Fonction au bureau") : null;
        return new AdherentPayload(p.seasonId(), lastName, firstName, email, phone, paid, paidAt, amount, comment,
                p.displayOrder(), role, function);
    }

    private static String clean(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String checkLength(String value, int max, String field) {
        if (value != null && value.length() > max) {
            throw new IllegalArgumentException(field + " trop long (" + max + " caractères au maximum)");
        }
        return value;
    }

    private static String fullName(String lastName, String firstName) {
        return firstName == null ? lastName : lastName + " " + firstName;
    }

    private static Date sqlDate(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Europe/Paris"));
    }

    private static Timestamp now() {
        return Timestamp.valueOf(LocalDateTime.now(ZoneId.of("Europe/Paris")).withNano(0));
    }
}
