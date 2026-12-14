package asso.gestion.festival;

import asso.gestion.admin.AdminEntryService;
import asso.gestion.admin.AdminEntryService.OwnerOption;
import asso.gestion.crypto.PasswordCipher;
import asso.gestion.festival.FestivalAdminDto.Payload;
import asso.gestion.member.ResponsiblePersons;
import asso.gestion.member.ResponsiblePersons.Responsible;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Types;
import java.text.Collator;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Administratif de la fête (table festival_admin_entries), avec les droits de l'Administratif général
 * ({@link AdminEntryService}) :
 * <ul>
 *   <li>création : tous les membres (la personne qui crée la fiche en devient propriétaire) ;</li>
 *   <li>modification : le propriétaire, le bureau et les administrateurs ;</li>
 *   <li>suppression : le bureau et les administrateurs (règle d'accès HTTP) ;</li>
 *   <li>changement de propriétaire : les administrateurs ;</li>
 *   <li>catégorie ({@link FestivalAdminCategoryService}) : choisie à la création, modifiable par toute personne
 *       pouvant modifier la fiche ;</li>
 *   <li>mot de passe : lu et modifié uniquement par le bureau et les administrateurs ; chiffré en base
 *       ({@link PasswordCipher}) ;</li>
 *   <li>référent (« administrateur » de la fiche) choisi dans la liste : identité d'un membre de la saison d'aujourd'hui,
 *       dont le nom est enregistré ({@link ResponsiblePersons}) ; un nom seul n'est jamais rapproché d'un membre.</li>
 * </ul>
 * L'interlocuteur (contact_enc) et le commentaire (notes_enc) sont chiffrés en base. Pas de commentaires multiples
 * ni de favoris. Une fiche inexistante est introuvable (404). Les écritures passent par
 * {@link FestivalAdminController}, qui les enregistre dans l'historique et vérifie les verrous d'édition.
 */
@Service
public class FestivalAdminService {

    /** Longueur maximale d'un mot de passe en clair (la colonne contient sa forme chiffrée, plus longue). */
    static final int MAX_PASSWORD_LENGTH = 200;

    private record Entry(long id, String name, String contactEnc, String notesEnc, String email, String phone,
                         String website, String identifier, String password, String administrator,
                         Long administratorPersonId, String ownerUsername, String ownerName, LocalDateTime updatedAt,
                         Long categoryId, Integer displayOrder) {}

    private static final String SELECT = """
            SELECT id, name, contact_enc, notes_enc, email, phone, website, identifier, password, administrator,
                   administrator_person_id, owner_username, owner_name, updated_at, category_id, display_order
            FROM festival_admin_entries
            """;
    private static final RowMapper<Entry> ENTRY = (rs, row) -> new Entry(rs.getLong("id"), rs.getString("name"),
            rs.getString("contact_enc"), rs.getString("notes_enc"), rs.getString("email"), rs.getString("phone"),
            rs.getString("website"), rs.getString("identifier"), rs.getString("password"), rs.getString("administrator"),
            rs.getObject("administrator_person_id", Long.class), rs.getString("owner_username"), rs.getString("owner_name"),
            rs.getObject("updated_at", LocalDateTime.class), rs.getObject("category_id", Long.class),
            rs.getObject("display_order", Integer.class));

    private final JdbcTemplate jdbc;
    private final CurrentUserService currentUser;
    private final PasswordCipher cipher;
    private final FestivalAdminCategoryService categories;
    private final AdminEntryService adminEntries;
    private final ResponsiblePersons responsibles;

    public FestivalAdminService(JdbcTemplate jdbc, CurrentUserService currentUser, PasswordCipher cipher,
                                FestivalAdminCategoryService categories, AdminEntryService adminEntries,
                                ResponsiblePersons responsibles) {
        this.jdbc = jdbc;
        this.responsibles = responsibles;
        this.currentUser = currentUser;
        this.cipher = cipher;
        this.categories = categories;
        this.adminEntries = adminEntries;
    }

    /** Toutes les fiches, par ordre alphabétique (sans tenir compte des accents ni des majuscules). */
    @Transactional(readOnly = true)
    public List<FestivalAdminDto> list() {
        CurrentUser user = currentUser.current();
        Collator collator = Collator.getInstance(Locale.FRENCH);
        collator.setStrength(Collator.PRIMARY);
        Map<Long, String> categoryNames = categories.names();
        Long defaultCategory = categories.defaultCategoryId();
        return jdbc.query(SELECT, ENTRY).stream()
                .sorted(Comparator.comparing((Entry e) -> e.name() == null ? "" : e.name(), collator)
                        .thenComparing(Entry::id))
                .map(e -> dto(e, user, categoryNames, defaultCategory))
                .toList();
    }

    /** Nom de la fiche pour les libellés de l'historique (« #id » si elle n'existe pas). */
    @Transactional(readOnly = true)
    public String name(long id) {
        return jdbc.queryForList("SELECT name FROM festival_admin_entries WHERE id = ?", String.class, id)
                .stream().findFirst().orElse("#" + id);
    }

    /** Droit de modification de l'utilisateur courant (fiche inexistante : bureau uniquement). */
    @Transactional(readOnly = true)
    public boolean canEdit(long id) {
        CurrentUser user = currentUser.current();
        return jdbc.query(SELECT + " WHERE id = ?", ENTRY, id).stream().findFirst()
                .map(e -> canEdit(e, user)).orElse(user.bureau());
    }

    /** Le propriétaire, le bureau et les administrateurs peuvent modifier la fiche. */
    private static boolean canEdit(Entry e, CurrentUser user) {
        return user.bureau() || e.ownerUsername() != null && e.ownerUsername().equalsIgnoreCase(user.username());
    }

    /** Création par tout membre, qui devient propriétaire ; la fiche est placée en dernier. */
    @Transactional
    public FestivalAdminDto create(Payload input) {
        CurrentUser user = currentUser.current();
        Fields fields = fields(input, null, user);
        Long category = input.categoryId() != null ? input.categoryId() : categories.defaultCategoryId();
        Integer max = jdbc.queryForObject("SELECT MAX(display_order) FROM festival_admin_entries", Integer.class);
        long id = insert("""
                        INSERT INTO festival_admin_entries (name, contact_enc, notes_enc, email, phone, website, identifier,
                            password, administrator, administrator_person_id, owner_username, owner_name, updated_at, category_id,
                            display_order)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, fields.name(), fields.contactEnc(), fields.notesEnc(), fields.email(), fields.phone(), fields.website(),
                fields.identifier(), fields.password(), fields.administrator(), fields.administratorPersonId(), user.username(),
                user.displayName(), now(), category, (max == null ? 0 : max) + 1);
        return dto(find(id), user);
    }

    /** Modification par le propriétaire, le bureau ou un administrateur (sinon AccessDeniedException → 403). */
    @Transactional
    public FestivalAdminDto update(long id, Payload input) {
        CurrentUser user = currentUser.current();
        Entry existing = find(id);
        if (!canEdit(existing, user)) {
            throw new AccessDeniedException("Seuls le propriétaire de la fiche, le bureau et les administrateurs peuvent la modifier");
        }
        Fields fields = fields(input, existing, user);
        jdbc.update("""
                        UPDATE festival_admin_entries SET name = ?, contact_enc = ?, notes_enc = ?, email = ?, phone = ?,
                            website = ?, identifier = ?, password = ?, administrator = ?, administrator_person_id = ?, updated_at = ?,
                            category_id = ?
                        WHERE id = ?
                        """, fields.name(), fields.contactEnc(), fields.notesEnc(), fields.email(), fields.phone(), fields.website(),
                fields.identifier(), fields.password(), fields.administrator(),
                new SqlParameterValue(Types.BIGINT, fields.administratorPersonId()), now(),
                input.categoryId() != null ? input.categoryId() : existing.categoryId(), id);
        return dto(find(id), user);
    }

    /** Administrateurs : attribue la fiche à une autre personne (ou à personne : bureau et administrateurs uniquement). */
    @Transactional
    public FestivalAdminDto changeOwner(long id, String username, String displayName) {
        CurrentUser user = currentUser.current();
        if (!user.admin()) {
            throw new AccessDeniedException("Changement de propriétaire réservé aux administrateurs");
        }
        find(id);
        String owner = username == null || username.isBlank() ? null : username.trim();
        String ownerName = owner == null ? null
                : displayName == null || displayName.isBlank() ? owner : displayName.trim();
        jdbc.update("UPDATE festival_admin_entries SET owner_username = ?, owner_name = ? WHERE id = ?", owner, ownerName, id);
        return dto(find(id), user);
    }

    /** Suppression : bureau uniquement (règle générale /api/** de SecurityConfig). */
    @Transactional
    public void delete(long id) {
        if (jdbc.update("DELETE FROM festival_admin_entries WHERE id = ?", id) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
    }

    /**
     * Propriétaires possibles : ceux de l'Administratif général ({@link AdminEntryService#ownerOptions()}) et les
     * propriétaires actuels des fiches de la fête.
     */
    @Transactional(readOnly = true)
    public List<OwnerOption> ownerOptions() {
        Map<String, String> byUsername = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        adminEntries.ownerOptions().forEach(o -> byUsername.put(o.username(), o.displayName()));
        jdbc.query("SELECT owner_username, owner_name FROM festival_admin_entries WHERE owner_username IS NOT NULL", rs -> {
            String username = rs.getString("owner_username");
            String name = rs.getString("owner_name");
            byUsername.putIfAbsent(username, name == null || name.isBlank() ? username : name);
        });
        return byUsername.entrySet().stream()
                .filter(e -> !"anonyme".equalsIgnoreCase(e.getKey()))
                .map(e -> new OwnerOption(e.getKey(), e.getValue()))
                .sorted((x, y) -> x.displayName().compareToIgnoreCase(y.displayName()))
                .toList();
    }

    /** Valeurs à enregistrer, validées et chiffrées. */
    private record Fields(String name, String contactEnc, String notesEnc, String email, String phone, String website,
                          String identifier, String password, String administrator, Long administratorPersonId) {}

    /**
     * Champs modifiables ; le mot de passe n'est calculé que pour le bureau et les administrateurs (sinon la valeur
     * enregistrée reste). Les textes chiffrés inchangés gardent leur valeur (pas de modification fantôme).
     */
    private Fields fields(Payload from, Entry existing, CurrentUser user) {
        if (from == null) {
            throw new IllegalArgumentException("Le nom est obligatoire");
        }
        String name = text(from.name(), 160);
        if (name == null) {
            throw new IllegalArgumentException("Le nom est obligatoire");
        }
        if (from.categoryId() != null) {
            categories.checkExists(from.categoryId());
        }
        String password = existing == null ? null : existing.password();
        if (user.bureau()) {
            String plain = text(from.password(), Integer.MAX_VALUE);
            if (plain != null && plain.length() > MAX_PASSWORD_LENGTH) {
                throw new IllegalArgumentException("Mot de passe trop long (" + MAX_PASSWORD_LENGTH + " caractères au maximum)");
            }
            password = storedPassword(password, plain);
        }
        // Référent : membre choisi dans la liste (son nom), sinon le nom seul ; le même que celui enregistré reste
        Responsible administrator = responsibles.chosenToday(from.administratorPersonId(), text(from.administrator(), 255),
                existing == null ? null : new Responsible(existing.administrator(), existing.administratorPersonId()));
        return new Fields(name,
                secured(existing == null ? null : existing.contactEnc(), text(from.contactPerson(), 160)),
                secured(existing == null ? null : existing.notesEnc(), text(from.comment(), 2000)),
                text(from.email(), 255), text(from.phone(), 255), text(from.website(), 255),
                text(from.identifier(), 255), password, administrator.name(), administrator.personId());
    }

    /**
     * Mot de passe enregistré (chiffré) : la valeur chiffrée actuelle est conservée si le mot de passe n'a pas changé,
     * ou s'il est vide alors que l'ancien ne peut pas être déchiffré (clé momentanément indisponible : l'interface n'a
     * pas pu l'afficher, il ne doit pas être effacé). Même règle que l'Administratif général.
     */
    private String storedPassword(String current, String plain) {
        if (PasswordCipher.isEncrypted(current)) {
            String previous = cipher.decryptOrNull(current);
            if (previous == null ? plain == null : previous.equals(plain)) {
                return current;
            }
        }
        return cipher.encrypt(plain);
    }

    /** Texte chiffré (clé obligatoire) ; valeur chiffrée actuelle conservée si le texte n'a pas changé. */
    private String secured(String previous, String next) {
        if (next == null) {
            return null;
        }
        return next.equals(clear(previous)) ? previous : cipher.encryptRequired(next);
    }

    private String clear(String value) {
        return value == null ? null : cipher.decrypt(value);
    }

    private Entry find(long id) {
        return jdbc.query(SELECT + " WHERE id = ?", ENTRY, id).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private FestivalAdminDto dto(Entry e, CurrentUser user) {
        return dto(e, user, categories.names(), categories.defaultCategoryId());
    }

    /** Le mot de passe (déchiffré) n'est transmis qu'au bureau et aux administrateurs ; catégorie inconnue : par défaut. */
    private FestivalAdminDto dto(Entry e, CurrentUser user, Map<Long, String> categoryNames, Long defaultCategory) {
        Long categoryId = e.categoryId() != null && categoryNames.containsKey(e.categoryId()) ? e.categoryId() : defaultCategory;
        return new FestivalAdminDto(e.id(), e.name(), blankToNull(clear(e.contactEnc())), e.email(), e.phone(),
                e.website(), e.identifier(), user.bureau() ? cipher.decryptOrNull(e.password()) : null,
                e.administrator(), e.administratorPersonId(), blankToNull(clear(e.notesEnc())), e.displayOrder(), e.ownerUsername(), e.ownerName(),
                e.updatedAt(), canEdit(e, user), categoryId, categoryId == null ? null : categoryNames.get(categoryId));
    }

    private long insert(String statement, Object... args) {
        var key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement(statement, new String[]{"id"});
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            return ps;
        }, key);
        return Objects.requireNonNull(key.getKey(), "Identifiant de la fiche absent").longValue();
    }

    /** Texte sans espaces autour, null s'il est vide ; 400 au-delà de maxLength caractères. */
    private static String text(String value, int maxLength) {
        String cleaned = blankToNull(value);
        if (cleaned != null && cleaned.length() > maxLength) {
            throw new IllegalArgumentException("Le texte ne peut pas dépasser " + maxLength + " caractères");
        }
        return cleaned;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    /** Heure de Paris, à la seconde (affichée dans la colonne « Mis à jour »). */
    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneId.of("Europe/Paris")).withNano(0);
    }
}
