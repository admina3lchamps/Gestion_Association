package asso.gestion.admin;

import asso.gestion.comment.CommentService;
import asso.gestion.crypto.PasswordCipher;
import asso.gestion.member.ResponsiblePersons;
import asso.gestion.member.ResponsiblePersons.Responsible;
import asso.gestion.model.AdminAccount;
import asso.gestion.repository.AdminAccountRepository;
import asso.gestion.security.CurrentUserService;
import asso.gestion.security.CurrentUserService.CurrentUser;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.text.Collator;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiConsumer;

/**
 * Onglet « Administratif » (comptes en ligne et contacts, communs à toutes les saisons).
 * <ul>
 *   <li>création : tous les membres (la personne qui crée l'entrée en devient propriétaire) ;</li>
 *   <li>modification : le propriétaire, le bureau et les administrateurs ;</li>
 *   <li>suppression : le bureau et les administrateurs (règle d'accès HTTP) ;</li>
 *   <li>changement de propriétaire : les administrateurs ;</li>
 *   <li>catégorie (sous-onglet, {@link AdminCategoryService}) : choisie à la création, modifiable par toute personne
 *       pouvant modifier l'entrée ;</li>
 *   <li>mot de passe : lu et modifié uniquement par le bureau et les administrateurs ; chiffré en base
 *       (voir {@link PasswordCipher}) ;</li>
 *   <li>référent (« administrateur » de l'entrée) choisi dans la liste : identité d'un membre de la saison d'aujourd'hui,
 *       dont le nom est enregistré ({@link ResponsiblePersons}) ; un nom seul n'est jamais rapproché d'un membre.</li>
 * </ul>
 * Les écritures passent par {@link AdminEntryController}, qui les enregistre dans l'historique et vérifie les verrous
 * d'édition. Les commentaires des entrées sont gérés par {@link CommentService} (cible ADMIN).
 */
@Service
public class AdminEntryService {

    public record OwnerOption(String username, String displayName) {}

    /** Longueur maximale d'un mot de passe en clair (la colonne contient sa forme chiffrée, plus longue). */
    static final int MAX_PASSWORD_LENGTH = 200;

    private final CommentService comments;

    private final AdminAccountRepository repository;
    private final CurrentUserService currentUser;
    private final JdbcTemplate jdbc;
    private final PasswordCipher cipher;
    private final AdminCategoryService categories;
    private final ResponsiblePersons responsibles;

    public AdminEntryService(AdminAccountRepository repository, CurrentUserService currentUser, JdbcTemplate jdbc,
                             CommentService comments, PasswordCipher cipher, AdminCategoryService categories,
                             ResponsiblePersons responsibles) {
        this.categories = categories;
        this.responsibles = responsibles;
        this.cipher = cipher;
        this.comments = comments;
        this.repository = repository;
        this.currentUser = currentUser;
        this.jdbc = jdbc;
    }

    /** Toutes les entrées, par ordre alphabétique, avec leurs commentaires et le droit de modification de chacune. */
    @Transactional(readOnly = true)
    public List<AdminEntryDto> list() {
        CurrentUser user = currentUser.current();
        // Ordre alphabétique (sans tenir compte des accents ni des majuscules)
        Map<Long, List<CommentService.CommentDto>> allComments = comments.all(CommentService.Target.ADMIN);
        Collator collator = Collator.getInstance(Locale.FRENCH);
        collator.setStrength(Collator.PRIMARY);
        Map<Long, String> categoryNames = categories.names();
        Long defaultCategory = categories.defaultCategoryId();
        return repository.findAll().stream()
                .sorted(Comparator.comparing((AdminAccount a) -> a.getName() == null ? "" : a.getName(), collator)
                        .thenComparing(AdminAccount::getId))
                .map(a -> dto(a, user, canEdit(a, user), allComments.get(a.getId()), categoryNames, defaultCategory))
                .toList();
    }

    /** Nom de l'entrée pour les libellés de l'historique (« #id » si elle n'existe pas). */
    @Transactional(readOnly = true)
    public String name(Long id) {
        return repository.findById(id).map(AdminAccount::getName).orElse("#" + id);
    }

    /** Le propriétaire, le bureau et les administrateurs peuvent modifier l'entrée. */
    public static boolean canEdit(AdminAccount a, CurrentUser user) {
        return user.bureau() || isOwner(a, user);
    }

    /** Droit de modification de l'utilisateur courant (entrée inexistante : bureau uniquement). */
    @Transactional(readOnly = true)
    public boolean canEdit(Long id) {
        CurrentUser user = currentUser.current();
        return repository.findById(id).map(a -> canEdit(a, user)).orElse(user.bureau());
    }

    private static boolean isOwner(AdminAccount a, CurrentUser user) {
        return a.getOwnerUsername() != null && a.getOwnerUsername().equalsIgnoreCase(user.username());
    }

    /** Création par tout membre, qui devient propriétaire ; l'entrée est placée en dernier. */
    @Transactional
    public AdminEntryDto create(AdminAccount input) {
        CurrentUser user = currentUser.current();
        AdminAccount entry = new AdminAccount();
        copyEditableFields(input, entry, user);
        if (entry.getCategoryId() == null) {
            entry.setCategoryId(categories.defaultCategoryId());
        }
        entry.setUpdatedAt(now());
        entry.setOwnerUsername(user.username());
        entry.setOwnerName(user.displayName());
        entry.setDisplayOrder(repository.findAll().stream()
                .map(AdminAccount::getDisplayOrder).filter(o -> o != null).max(Integer::compare).orElse(0) + 1);
        CommentService.normalize(input.getComment());
        AdminAccount saved = repository.save(entry);
        comments.add(CommentService.Target.ADMIN, saved.getId(), input.getComment());
        return dto(saved, user, true, comments.of(CommentService.Target.ADMIN, saved.getId()));
    }

    /** Modification par le propriétaire, le bureau ou un administrateur (sinon AccessDeniedException → 403). */
    @Transactional
    public AdminEntryDto update(Long id, AdminAccount input) {
        CurrentUser user = currentUser.current();
        AdminAccount existing = find(id);
        if (!canEdit(existing, user)) {
            throw new AccessDeniedException("Seuls le propriétaire de l'entrée, le bureau et les administrateurs peuvent la modifier");
        }
        copyEditableFields(input, existing, user);
        existing.setUpdatedAt(now());
        return dto(repository.save(existing), user, true, comments.of(CommentService.Target.ADMIN, id));
    }

    /** Administrateurs : attribue l'entrée à une autre personne (ou à personne : bureau et administrateurs uniquement). */
    @Transactional
    public AdminEntryDto changeOwner(Long id, String username, String displayName) {
        CurrentUser user = currentUser.current();
        if (!user.admin()) {
            throw new AccessDeniedException("Changement de propriétaire réservé aux administrateurs");
        }
        AdminAccount existing = find(id);
        if (username == null || username.isBlank()) {
            existing.setOwnerUsername(null);
            existing.setOwnerName(null);
        } else {
            existing.setOwnerUsername(username.trim());
            existing.setOwnerName(displayName == null || displayName.isBlank() ? username.trim() : displayName.trim());
        }
        return dto(repository.save(existing), user, canEdit(existing, user),
                comments.of(CommentService.Target.ADMIN, id));
    }

    /** Suppression : bureau uniquement (règle générale /api/** de SecurityConfig). */
    @Transactional
    public void delete(Long id) {
        repository.deleteById(id);
    }

    /**
     * Propriétaires possibles : personnes ayant déjà utilisé l'application (historique) et propriétaires actuels.
     */
    @Transactional(readOnly = true)
    public List<OwnerOption> ownerOptions() {
        Map<String, String> byUsername = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        // Nom affiché le plus parlant : un vrai nom plutôt que l'identifiant de connexion
        BiConsumer<String, String> add = (username, name) -> byUsername.merge(username,
                name == null || name.isBlank() ? username : name,
                (old, candidate) -> old.equalsIgnoreCase(username) ? candidate : old);
        jdbc.query("SELECT username, display_name FROM change_log WHERE username IS NOT NULL ORDER BY id DESC",
                rs -> { add.accept(rs.getString("username"), rs.getString("display_name")); });
        jdbc.query("SELECT username, COALESCE(custom_name, display_name) AS display_name FROM app_users WHERE hidden = FALSE",
                rs -> { add.accept(rs.getString("username"), rs.getString("display_name")); });
        for (AdminAccount a : repository.findAll()) {
            if (a.getOwnerUsername() != null) {
                add.accept(a.getOwnerUsername(), a.getOwnerName());
            }
        }
        CurrentUser me = currentUser.current();
        add.accept(me.username(), me.displayName());
        return byUsername.entrySet().stream()
                .filter(e -> !"anonyme".equalsIgnoreCase(e.getKey()))
                .map(e -> new OwnerOption(e.getKey(), e.getValue() == null || e.getValue().isBlank() ? e.getKey() : e.getValue()))
                .sorted((x, y) -> x.displayName().compareToIgnoreCase(y.displayName()))
                .toList();
    }

    /** Heure de Paris, à la seconde (affichée dans la colonne « Mis à jour »). */
    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneId.of("Europe/Paris")).withNano(0);
    }

    private AdminAccount find(Long id) {
        return repository.findById(id).orElseThrow(() -> new IllegalArgumentException("Entrée introuvable : " + id));
    }

    private AdminEntryDto dto(AdminAccount a, CurrentUser user, boolean editable,
                              List<CommentService.CommentDto> entryComments) {
        return dto(a, user, editable, entryComments, categories.names(), categories.defaultCategoryId());
    }

    /**
     * Le mot de passe (déchiffré) n'est transmis qu'au bureau et aux administrateurs. Catégorie inconnue ou vide :
     * catégorie par défaut.
     */
    private AdminEntryDto dto(AdminAccount a, CurrentUser user, boolean editable,
                              List<CommentService.CommentDto> entryComments, Map<Long, String> categoryNames,
                              Long defaultCategory) {
        Long categoryId = a.getCategoryId() != null && categoryNames.containsKey(a.getCategoryId())
                ? a.getCategoryId() : defaultCategory;
        return AdminEntryDto.of(a, user.bureau() ? cipher.decryptOrNull(a.getPassword()) : null, editable, entryComments,
                categoryId, categoryId == null ? null : categoryNames.get(categoryId));
    }

    /**
     * Mot de passe enregistré (chiffré) : la valeur chiffrée actuelle est conservée si le mot de passe n'a pas changé
     * (pas de modification fantôme dans l'historique), ou s'il est vide alors que l'ancien ne peut pas être déchiffré
     * (clé momentanément indisponible : l'interface n'a pas pu l'afficher, il ne doit pas être effacé).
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

    /** Champs modifiables ; le mot de passe n'est pris en compte que pour le bureau et les administrateurs. */
    private void copyEditableFields(AdminAccount from, AdminAccount to, CurrentUser user) {
        if (from.getName() == null || from.getName().isBlank()) {
            throw new IllegalArgumentException("Le nom est obligatoire");
        }
        to.setName(from.getName().trim());
        to.setContactPerson(blankToNull(from.getContactPerson()));
        to.setEmail(blankToNull(from.getEmail()));
        to.setPhone(blankToNull(from.getPhone()));
        to.setWebsite(blankToNull(from.getWebsite()));
        to.setIdentifier(blankToNull(from.getIdentifier()));
        // Référent : membre choisi dans la liste (son nom), sinon le nom seul ; le même que celui enregistré reste
        Responsible administrator = responsibles.chosenToday(from.getAdministratorPersonId(), blankToNull(from.getAdministrator()),
                new Responsible(to.getAdministrator(), to.getAdministratorPersonId()));
        to.setAdministrator(administrator.name());
        to.setAdministratorPersonId(administrator.personId());
        // Catégorie absente de la requête : inchangée
        if (from.getCategoryId() != null) {
            categories.checkExists(from.getCategoryId());
            to.setCategoryId(from.getCategoryId());
        }
        if (user.bureau()) {
            String plain = blankToNull(from.getPassword());
            if (plain != null && plain.length() > MAX_PASSWORD_LENGTH) {
                throw new IllegalArgumentException("Mot de passe trop long (" + MAX_PASSWORD_LENGTH + " caractères au maximum)");
            }
            to.setPassword(storedPassword(to.getPassword(), plain));
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
