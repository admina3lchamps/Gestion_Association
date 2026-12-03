package asso.gestion.accounting;

import asso.gestion.accounting.AccountingService.Account;
import asso.gestion.accounting.AccountingService.Book;
import asso.gestion.accounting.AccountingService.Category;
import asso.gestion.accounting.AccountingService.Entry;
import asso.gestion.accounting.AccountingService.Exercise;
import asso.gestion.accounting.AccountingService.Scope;
import asso.gestion.crypto.PasswordCipher;
import asso.gestion.history.ChangeLogService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Réunit une comptabilité à part avec la principale, sans ressaisie : pour une comptabilité créée à part alors que son
 * argent est sur les comptes de l'association (la Gym, par exemple), dont les recettes et les dépenses doivent compter
 * dans ces comptes tout en gardant leur résultat à part — le rôle d'un rattachement.
 * <ul>
 *   <li>chaque écriture passe sur un compte <b>du même type</b> de la principale (correspondance choisie, deux comptes
 *       n'allant jamais vers le même) ; sa nature et son rattachement ajouté y sont retrouvés par leur nom, sans tenir
 *       compte de la casse, ou créés ; une écriture sans rattachement reçoit celui qui est choisi, les autres gardent
 *       le leur ; chèques et remises restent liés, les justificatifs suivent leur écriture ;</li>
 *   <li>le <b>solde de départ</b> de ses comptes est de l'argent déjà compté dans ceux de la principale : il n'y est
 *       jamais ajouté, et la réunion ne fait rien afficher de plus. Il est gardé avec le rattachement choisi (son solde
 *       de départ), dont le solde n'est suivi que si le trésorier le demande (« Suivre son solde ») ; un rattachement
 *       que le trésorier suivait dans la comptabilité réunie, lui, reste suivi dans la principale ;</li>
 *   <li>rien n'est deviné : ce qui empêche la réunion est dit ({@link MergePlan#blockers}) — exercice clos dans la
 *       comptabilité à réunir (ses écritures ne changent plus), écriture hors d'un exercice ouvert de la principale,
 *       type de compte qui y manque, solde de départ à garder alors qu'un exercice y est clos, limites dépassées —
 *       et tout est revérifié au moment de la faire.</li>
 * </ul>
 * Deux actions de l'Historique : d'abord ce qui manque dans la principale (natures, rattachements), puis la réunion
 * elle-même, qui ne crée aucune ligne — un administrateur l'annule donc par l'Historique (annuler une action défait
 * d'abord ses créations : les écritures qui les citeraient encore l'en empêcheraient). L'auteur ne l'annule pas par
 * « Annuler » : la comptabilité réunie est supprimée ({@link AccountingUndoRule}).
 */
@Service
public class AccountingMergeService {

    private static final String GYM = "gym";
    private static final String GENERAL = "general";
    private static final String NEW = "new";
    private static final String SCOPE = "scope:";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final Map<String, String> KINDS = AccountingService.ACCOUNT_KIND_NAMES;
    private static final String CHANGED = "La comptabilité principale a changé pendant la réunion : recommencez";

    /**
     * Ce que ferait la réunion, pour la fenêtre qui la propose.
     *
     * @param opening        somme des soldes de départ des comptes de la comptabilité : gardée avec le rattachement choisi,
     *                       sans que son solde soit suivi pour autant (rien ne s'affiche à part)
     * @param scopes         rattachements que peuvent recevoir les écritures qui n'en ont pas ; {@code suggestedScope} : celui proposé
     * @param accounts       comptes qui portent des écritures, et les comptes de la principale qui peuvent les recevoir
     * @param keptCount      écritures déjà rattachées (événement, rattachement ajouté) : elles gardent leur rattachement et ne
     *                       comptent donc pas dans les recettes et les dépenses du rattachement choisi ; {@code keptNet} : leurs
     *                       recettes moins leurs dépenses
     * @param newCategories  natures à créer dans la principale ; {@code newScopes} : rattachements à y créer
     * @param blockers       ce qui empêche la réunion, quel que soit le choix
     */
    public record MergePlan(long bookId, String name, int entryCount, BigDecimal opening, List<ScopeChoice> scopes, String suggestedScope,
                            List<AccountMove> accounts, int keptCount, BigDecimal keptNet, List<String> newCategories, List<String> newScopes,
                            List<String> blockers) {}

    /** @param key {@code gym}, {@code general}, {@code scope:<id>} ou {@code new} ; {@code refusal} : pourquoi ce choix est impossible */
    public record ScopeChoice(String key, String label, String refusal) {}

    /** @param suggested compte de la principale proposé (même nom, sinon le premier libre du même type) ; null : aucun */
    public record AccountMove(long id, String name, String kind, int entryCount, Long suggested, List<Target> targets) {}

    public record Target(long id, String name) {}

    /** @param accounts compte de la comptabilité à réunir → compte de la principale qui reçoit ses écritures */
    public record MergePayload(String scope, Map<Long, Long> accounts) {}

    /** Ce que la base dit à cet instant, et l'aperçu qui en découle. */
    private record Reading(Book book, List<Entry> entries, List<Category> categories, List<Scope> scopes, List<Category> mainCategories,
                           List<Scope> mainScopes, MergePlan plan) {}

    /** Réunion vérifiée : rattachement choisi, et compte de la principale de chaque compte qui porte des écritures. */
    private record Resolved(Reading now, String scope, Map<Long, Long> accounts) {}

    private final AccountingService accounting;
    private final AccountingScopeService scopeService;
    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final PasswordCipher cipher;

    public AccountingMergeService(AccountingService accounting, AccountingScopeService scopeService, JdbcTemplate jdbc,
                                  ChangeLogService changeLog, PasswordCipher cipher) {
        this.accounting = accounting;
        this.scopeService = scopeService;
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.cipher = cipher;
    }

    /** Aperçu de la réunion : rien n'est modifié. Comptabilité inconnue : 404. */
    public MergePlan plan(long bookId) {
        return read(accounting.book(bookId)).plan();
    }

    public void merge(long bookId, MergePayload payload) {
        Book book = accounting.book(bookId);
        changeLog.record("Comptabilité : natures et rattachements repris de « " + book.name() + " »", () -> prepare(resolve(book, payload)));
        changeLog.record("Comptabilité : comptabilité « " + book.name() + " » réunie avec la principale", () -> move(resolve(book, payload)));
    }

    private Reading read(Book book) {
        List<Account> accounts = accounting.accounts(book);
        List<Entry> entries = accounting.entries(book);
        List<Category> categories = accounting.categories(book);
        List<Scope> scopes = accounting.scopes(book);
        List<Account> mainAccounts = accounting.accounts(Book.MAIN);
        List<Category> mainCategories = accounting.categories(Book.MAIN);
        List<Scope> mainScopes = accounting.scopes(Book.MAIN).stream().filter(s -> !s.gym()).toList();
        List<Exercise> mainExercises = accounting.exercises((Long) null);
        List<String> blockers = new ArrayList<>();

        // Un exercice clos ne change plus, par aucune route : la réunion, qui déplace ses écritures, attend qu'il soit rouvert
        accounting.exercises(book.column()).stream().filter(Exercise::closed).findFirst().ifPresent(x -> blockers.add("L'exercice « "
                + x.label() + " » de cette comptabilité est clos : ses écritures ne se déplacent plus. Un administrateur peut le rouvrir "
                + "(rubrique Bilan), puis la réunion se fait"));

        // Chaque écriture doit trouver, à sa date, un exercice ouvert dans la principale ; sinon, la raison dit quoi faire
        List<LocalDate> uncovered = entries.stream().map(Entry::date).filter(date -> !AccountingService.writable(mainExercises, date)).sorted().toList();
        if (!uncovered.isEmpty() && mainExercises.isEmpty()) {
            blockers.add("La principale n'a aucun exercice : ouvrez-y d'abord un exercice qui couvre ces écritures (la plus ancienne est datée du "
                    + DAY.format(uncovered.get(0)) + ")");
        } else if (!uncovered.isEmpty()) {
            LocalDate start = mainExercises.get(0).start();
            List<LocalDate> early = uncovered.stream().filter(date -> date.isBefore(start)).toList();
            List<LocalDate> closed = uncovered.stream().filter(date -> !date.isBefore(start)).toList();
            if (!early.isEmpty()) {
                blockers.add(dated(early) + (early.size() == 1 ? " précède" : " précèdent") + " le premier exercice de la principale, qui commence le "
                        + DAY.format(start) + " : avancez le début de cet exercice (Bilan › « Modifier l'exercice… »), ou corrigez "
                        + (early.size() == 1 ? "la date de cette écriture" : "la date de ces écritures"));
            }
            if (!closed.isEmpty()) {
                blockers.add(dated(closed) + (closed.size() == 1 ? " n'est" : " ne sont") + " dans aucun exercice ouvert de la principale : rouvrez "
                        + "l'exercice clos qui " + (closed.size() == 1 ? "la" : "les") + " couvre, ou ouvrez l'exercice suivant");
            }
        }

        // Comptes qui portent des écritures : chacun vers un compte du même type, proposé par son nom d'abord
        Map<Long, Integer> use = new HashMap<>();
        for (Entry e : entries) {
            use.merge(e.accountId(), 1, Integer::sum);
            if (e.toAccountId() != null) {
                use.merge(e.toAccountId(), 1, Integer::sum);
            }
        }
        List<Account> moving = accounts.stream().filter(a -> use.containsKey(a.id())).toList();
        Map<Long, Long> suggested = new HashMap<>();
        Set<Long> taken = new HashSet<>();
        for (boolean sameName : new boolean[]{true, false}) {
            for (Account a : moving) {
                if (!suggested.containsKey(a.id())) {
                    mainAccounts.stream().filter(m -> m.kind().equals(a.kind()) && !taken.contains(m.id())
                            && (!sameName || m.name().equalsIgnoreCase(a.name()))).findFirst().ifPresent(m -> {
                                suggested.put(a.id(), m.id());
                                taken.add(m.id());
                            });
                }
            }
        }
        List<AccountMove> moves = moving.stream().map(a -> new AccountMove(a.id(), a.name(), a.kind(), use.get(a.id()), suggested.get(a.id()),
                mainAccounts.stream().filter(m -> m.kind().equals(a.kind())).map(m -> new Target(m.id(), m.name())).toList())).toList();
        for (String kind : AccountingService.ACCOUNT_KINDS) {
            List<Account> wanted = moving.stream().filter(a -> a.kind().equals(kind)).toList();
            long available = mainAccounts.stream().filter(m -> m.kind().equals(kind)).count();
            if (wanted.size() > available) {
                blockers.add(available == 0
                        ? "La principale n'a aucun compte de type « " + KINDS.get(kind) + " » pour recevoir « " + wanted.get(0).name()
                        + " » : créez-le d'abord (« Réglages » › « Comptes… »)"
                        : "La principale n'a pas assez de comptes de type « " + KINDS.get(kind) + " » (" + available + " pour " + wanted.size()
                        + " à reprendre) : créez-en d'abord (« Réglages » › « Comptes… »)");
            }
        }

        // Solde de départ : gardé avec le rattachement choisi — dont le solde de départ, suivi ou non, ne bouge plus, comme
        // celui d'un compte, dès qu'un exercice de la principale est clos. Celui d'un compte « compté dans » un autre n'y
        // entre pas : il est déjà compris dans celui du compte qui le reçoit
        Map<Long, Long> counted = AccountingService.countedIn(accounts);
        BigDecimal opening = accounts.stream().filter(a -> !counted.containsKey(a.id())).map(Account::opening)
                .reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
        boolean carried = opening.signum() != 0 || scopes.stream().anyMatch(s -> s.tracked() && s.opening().signum() != 0);
        if (carried) {
            mainExercises.stream().filter(Exercise::closed).findFirst().ifPresent(x -> blockers.add("Le solde de départ de cette comptabilité ne "
                    + "peut pas être gardé : l'exercice « " + x.label() + " » de la principale est clos, et le solde de départ d'un rattachement "
                    + "ne s'y modifie plus. Rouvrez-le d'abord, ou remettez ce solde de départ à zéro"));
        }

        // Natures et rattachements portés par les écritures (ou suivis) qui manquent dans la principale
        Set<Long> usedNatures = entries.stream().map(Entry::natureId).filter(Objects::nonNull).collect(Collectors.toSet());
        List<String> newCategories = categories.stream().filter(c -> usedNatures.contains(c.id())).map(Category::name)
                .filter(name -> mainCategories.stream().noneMatch(m -> m.name().equalsIgnoreCase(name))).toList();
        Set<Long> usedScopes = entries.stream().map(Entry::scopeId).filter(Objects::nonNull).collect(Collectors.toSet());
        List<String> newScopes = scopes.stream().filter(s -> usedScopes.contains(s.id()) || s.tracked()).map(Scope::name)
                .filter(name -> mainScopes.stream().noneMatch(m -> m.name().equalsIgnoreCase(name))).toList();
        if (mainCategories.size() + newCategories.size() > AccountingService.MAX_CATEGORIES) {
            blockers.add("La principale aurait trop de natures (" + AccountingService.MAX_CATEGORIES + " au plus) : supprimez-en d'abord");
        }
        if (mainScopes.size() + newScopes.size() > AccountingScopeService.MAX_SCOPES) {
            blockers.add("La principale aurait trop de rattachements (" + AccountingScopeService.MAX_SCOPES + " au plus) : supprimez-en d'abord");
        }

        // Écritures déjà rattachées : elles gardent leur rattachement
        int keptCount = 0;
        BigDecimal keptNet = BigDecimal.ZERO.setScale(2);
        for (Entry e : entries) {
            if (!"TRANSFER".equals(e.kind()) && (e.gym() || e.eventId() != null || e.scopeId() != null)) {
                keptCount++;
                if (e.pending() == null) {
                    keptNet = keptNet.add("INCOME".equals(e.kind()) ? e.amount() : e.amount().negate());
                }
            }
        }

        // Rattachements que peuvent recevoir les écritures qui n'en ont pas
        List<ScopeChoice> choices = new ArrayList<>();
        boolean otherGym = accounting.books().stream().anyMatch(b -> b.gym() && b.id() != book.id());
        if (!otherGym) {
            choices.add(new ScopeChoice(GYM, AccountingService.GYM_SCOPE, null));
        }
        choices.add(new ScopeChoice(GENERAL, AccountingService.GENERAL_SCOPE, opening.signum() == 0 ? null
                : "« " + AccountingService.GENERAL_SCOPE + " » n'a pas de solde de départ : celui de cette comptabilité ne peut pas y être gardé"));
        mainScopes.forEach(s -> choices.add(new ScopeChoice(SCOPE + s.id(), s.name(), null)));
        Scope homonym = mainScopes.stream().filter(s -> s.name().equalsIgnoreCase(book.name())).findFirst().orElse(null);
        boolean original = book.name().equalsIgnoreCase(AccountingService.GYM_SCOPE) || book.name().equalsIgnoreCase(AccountingService.GENERAL_SCOPE);
        if (homonym == null && !original) {
            int more = newScopes.stream().anyMatch(name -> name.equalsIgnoreCase(book.name())) ? 0 : 1;
            choices.add(new ScopeChoice(NEW, "Nouveau rattachement « " + book.name() + " »",
                    mainScopes.size() + newScopes.size() + more <= AccountingScopeService.MAX_SCOPES ? null
                            : "La principale aurait trop de rattachements (" + AccountingScopeService.MAX_SCOPES + " au plus)"));
        }
        String wished = !otherGym && (book.gym() || book.name().toLowerCase(Locale.ROOT).startsWith("gym")) ? GYM
                : homonym != null ? SCOPE + homonym.id() : NEW;
        String suggestedScope = choices.stream().filter(c -> c.refusal() == null && c.key().equals(wished)).map(ScopeChoice::key).findFirst()
                .orElseGet(() -> choices.stream().filter(c -> c.refusal() == null && c.key().equals(GENERAL)).map(ScopeChoice::key).findFirst()
                        .orElseGet(() -> choices.stream().filter(c -> c.refusal() == null).map(ScopeChoice::key).findFirst().orElse(GENERAL)));

        return new Reading(book, entries, categories, scopes, mainCategories, mainScopes, new MergePlan(book.id(), book.name(), entries.size(),
                opening, choices, suggestedScope, moves, keptCount, keptNet, newCategories, newScopes, blockers));
    }

    /** « 1 écriture, datée du … » ou « 3 écritures, datées du … au … » (dates triées). */
    private static String dated(List<LocalDate> dates) {
        return dates.size() == 1 ? "1 écriture, datée du " + DAY.format(dates.get(0)) + ","
                : dates.size() + " écritures, datées du " + DAY.format(dates.get(0)) + " au " + DAY.format(dates.get(dates.size() - 1)) + ",";
    }

    /** Relit la base et vérifie la demande ; à appeler dans chaque action de l'Historique, sous son verrou. */
    private Resolved resolve(Book book, MergePayload payload) {
        Reading now = read(accounting.book(book.id()));
        MergePlan plan = now.plan();
        if (!plan.blockers().isEmpty()) {
            throw new IllegalArgumentException(plan.blockers().get(0));
        }
        if (payload == null || payload.scope() == null) {
            throw new IllegalArgumentException("Choisissez le rattachement que recevront les écritures");
        }
        // « Nouveau rattachement » désigne celui qui porte le nom de la comptabilité : une fois créé (par la première
        // action de cette réunion), c'est lui
        String key = !NEW.equals(payload.scope()) ? payload.scope() : now.mainScopes().stream()
                .filter(s -> s.name().equalsIgnoreCase(now.book().name())).map(s -> SCOPE + s.id()).findFirst().orElse(NEW);
        ScopeChoice choice = plan.scopes().stream().filter(c -> c.key().equals(key)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Ce rattachement n'est pas proposé pour cette réunion"));
        if (choice.refusal() != null) {
            throw new IllegalArgumentException(choice.refusal());
        }
        Map<Long, Long> targets = new HashMap<>();
        for (AccountMove move : plan.accounts()) {
            Long target = payload.accounts() == null ? null : payload.accounts().get(move.id());
            if (target == null || move.targets().stream().noneMatch(t -> t.id() == target) || targets.containsValue(target)) {
                throw new IllegalArgumentException("Correspondance des comptes incorrecte : chaque compte va vers un compte du même type de "
                        + "la principale, et deux comptes ne vont pas vers le même");
            }
            targets.put(move.id(), target);
        }
        return new Resolved(now, choice.key(), targets);
    }

    /** Première action : ce qui manque dans la principale. Rien à créer : rien n'est inscrit dans l'Historique. */
    private void prepare(Resolved merge) {
        MergePlan plan = merge.now().plan();
        for (String name : plan.newCategories()) {
            jdbc.update("INSERT INTO accounting_categories (name, display_order, book_id) VALUES (?, ?, NULL)", name,
                    accounting.nextOrder("accounting_categories", Book.MAIN));
        }
        plan.newScopes().forEach(name -> scopeService.insertRow(Book.MAIN, name, false));
        if (NEW.equals(merge.scope()) && plan.newScopes().stream().noneMatch(name -> name.equalsIgnoreCase(plan.name()))) {
            scopeService.insertRow(Book.MAIN, plan.name(), false);
        }
        if (GYM.equals(merge.scope())) {
            scopeService.ensureGymRow();
        }
    }

    /** Seconde action : les écritures changent de compte, de nature et de rattachement ; la comptabilité, vidée, est supprimée. */
    private void move(Resolved merge) {
        Reading now = merge.now();
        Map<Long, Long> natures = new HashMap<>();
        for (Category c : now.categories()) {
            now.mainCategories().stream().filter(m -> m.name().equalsIgnoreCase(c.name())).findFirst().ifPresent(m -> natures.put(c.id(), m.id()));
        }
        Map<Long, Long> scopes = new HashMap<>();
        for (Scope s : now.scopes()) {
            now.mainScopes().stream().filter(m -> m.name().equalsIgnoreCase(s.name())).findFirst().ifPresent(m -> scopes.put(s.id(), m.id()));
        }
        boolean toGym = GYM.equals(merge.scope());
        Long target = toGym ? Long.valueOf(scopeService.ensureGymRow())
                : GENERAL.equals(merge.scope()) ? null
                : NEW.equals(merge.scope()) ? now.mainScopes().stream().filter(m -> m.name().equalsIgnoreCase(now.book().name())).map(Scope::id)
                        .findFirst().orElseThrow(() -> new IllegalArgumentException(CHANGED))
                : Long.valueOf(merge.scope().substring(SCOPE.length()));

        for (Entry e : now.entries()) {
            // Sans rattachement (ni Gym, ni événement, ni rattachement ajouté) : elle reçoit celui qui est choisi
            boolean free = !"TRANSFER".equals(e.kind()) && !e.gym() && e.eventId() == null && e.scopeId() == null;
            Long nature = e.natureId() == null ? null : required(natures.get(e.natureId()));
            Long scope = e.scopeId() != null ? required(scopes.get(e.scopeId())) : free && !toGym ? target : null;
            jdbc.update("UPDATE accounting_entries SET account_id = ?, to_account_id = ?, nature_id = ?, scope_id = ?, gym = ? WHERE id = ?",
                    required(merge.accounts().get(e.accountId())), e.toAccountId() == null ? null : required(merge.accounts().get(e.toAccountId())),
                    nature, scope, e.gym() || (free && toGym), e.id());
        }

        // Soldes de départ : jamais dans un compte. Celui des comptes est gardé avec le rattachement choisi, dont le suivi
        // ne change pas (la réunion ne fait rien afficher à part) ; celui d'un rattachement que le trésorier suivait va à
        // son homonyme de la principale, qui est suivi à son tour
        if (now.plan().opening().signum() != 0) {
            keep(required(target), now.plan().opening());
        }
        for (Scope s : now.scopes()) {
            if (s.tracked()) {
                long homonym = required(scopes.get(s.id()));
                jdbc.update("UPDATE accounting_scopes SET tracked = TRUE WHERE id = ? AND tracked = FALSE", homonym);
                keep(homonym, s.opening());
            }
        }

        long id = now.book().id();
        jdbc.update("DELETE FROM accounting_exercises WHERE book_id = ?", id);
        jdbc.update("DELETE FROM accounting_scopes WHERE book_id = ?", id);
        jdbc.update("DELETE FROM accounting_categories WHERE book_id = ?", id);
        jdbc.update("DELETE FROM accounting_accounts WHERE book_id = ?", id);
        jdbc.update("DELETE FROM accounting_books WHERE id = ?", id);
    }

    /** Le solde de départ du rattachement reçoit ce montant ; son suivi (« Suivre son solde ») n'y change pas. */
    private void keep(long scopeId, BigDecimal amount) {
        if (amount.signum() != 0) {
            BigDecimal current = accounting.money(jdbc.queryForObject("SELECT opening_enc FROM accounting_scopes WHERE id = ?", String.class, scopeId));
            jdbc.update("UPDATE accounting_scopes SET opening_enc = ? WHERE id = ?", cipher.encryptRequired(current.add(amount).toPlainString()), scopeId);
        }
    }

    /**
     * Ce que la première action a créé, ou ce que la demande désigne, doit être là : sinon la principale a changé
     * entre-temps. Rend un {@code Long} : dans une expression conditionnelle, un {@code long} ferait déballer l'autre
     * branche, qui peut être absente.
     */
    private static Long required(Long id) {
        if (id == null) {
            throw new IllegalArgumentException(CHANGED);
        }
        return id;
    }
}
