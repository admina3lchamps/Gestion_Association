package asso.gestion.accounting;

import asso.gestion.accounting.AccountingService.Book;
import asso.gestion.accounting.AccountingService.Scope;
import asso.gestion.crypto.PasswordCipher;
import asso.gestion.history.ChangeLogService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;

/**
 * Rattachements ajoutés par le trésorier (« Buvette », « Tournoi »…), propres à chaque comptabilité : une écriture en
 * porte un à la place d'un événement ou de la « Section Gym ». Un rattachement — la « Section Gym » comprise — peut
 * <b>suivre son solde</b> : solde de départ + recettes − dépenses rattachées, cumulé d'un exercice à l'autre comme
 * celui d'un compte. Ce solde est une part de l'argent déjà compté dans les comptes : ni lui ni son solde de départ
 * ne s'ajoutent à un compte ou au total.
 * <p>
 * La « Section Gym » reste portée par la colonne {@code gym} des écritures ; ses réglages (solde suivi, solde de
 * départ) sont dans une ligne marquée {@code gym}, créée au besoin, que rien ne renomme ni ne supprime.
 * La lecture est dans {@link AccountingService#overview} ; ici, les écritures.
 */
@Service
public class AccountingScopeService {

    static final int MAX_SCOPES = 50;
    private static final String FROZEN = "Le solde de départ ne se modifie plus : l'exercice « %s » est clos";

    /** Champ absent : inchangé. Le nom est ignoré pour la « Section Gym ». */
    public record ScopePayload(String name, Boolean tracked, BigDecimal openingBalance) {}

    private final AccountingService accounting;
    private final JdbcTemplate jdbc;
    private final ChangeLogService changeLog;
    private final PasswordCipher cipher;

    public AccountingScopeService(AccountingService accounting, JdbcTemplate jdbc, ChangeLogService changeLog, PasswordCipher cipher) {
        this.accounting = accounting;
        this.jdbc = jdbc;
        this.changeLog = changeLog;
        this.cipher = cipher;
    }

    public void create(Long bookId, String rawName) {
        Book book = accounting.book(bookId);
        String name = scopeName(rawName);
        changeLog.record(book.prefix() + "ajout du rattachement « " + name + " »", () -> {
            List<Scope> scopes = added(book);
            if (scopes.size() >= MAX_SCOPES) {
                throw new IllegalArgumentException("Trop de rattachements (" + MAX_SCOPES + " au plus)");
            }
            AccountingService.requireFree(scopes.stream().map(Scope::name).toList(), name, null, "Un rattachement porte déjà ce nom");
            insertRow(book, name, false);
        });
    }

    /** Nom, suivi du solde, solde de départ d'un rattachement ajouté. Celui d'une autre comptabilité est introuvable. */
    public void update(Long bookId, long id, ScopePayload received) {
        Book book = accounting.book(bookId);
        Scope existing = added(book, id);
        ScopePayload payload = received == null ? new ScopePayload(null, null, null) : received;
        String name = payload.name() == null ? existing.name() : scopeName(payload.name());
        boolean renamedOnly = !name.equals(existing.name()) && (payload.tracked() == null || payload.tracked() == existing.tracked())
                && (payload.openingBalance() == null || payload.openingBalance().compareTo(existing.opening()) == 0);
        changeLog.record(book.prefix() + (renamedOnly ? "rattachement « " + existing.name() + " » renommé en « " + name + " »"
                : "rattachement « " + existing.name() + " » modifié"), () -> {
            Scope current = added(book, id);
            AccountingService.requireFree(added(book).stream().map(Scope::name).toList(), name, current.name(), "Un rattachement porte déjà ce nom");
            jdbc.update("UPDATE accounting_scopes SET name = ? WHERE id = ? AND name <> ?", name, id, name);
            track(book, current, payload);
        });
    }

    /** Suivi du solde et solde de départ de la « Section Gym » : dans la principale seulement. */
    public void updateGym(Long bookId, ScopePayload payload) {
        Book book = accounting.book(bookId);
        if (book.id() != 0) {
            throw new IllegalArgumentException("La « Section Gym » n'existe que dans la comptabilité principale");
        }
        changeLog.record(book.prefix() + "rattachement « " + AccountingService.GYM_SCOPE + " » modifié", () -> {
            long id = ensureGymRow();
            track(book, accounting.scopes(book).stream().filter(s -> s.id() == id).findFirst().orElseThrow(), payload);
        });
    }

    /**
     * Ligne des réglages de la « Section Gym », créée si elle manque ; rend son identifiant. À appeler dans une action
     * de l'Historique ({@code changeLog.record}) : la création y est inscrite, et son verrou écarte un doublon.
     */
    long ensureGymRow() {
        return accounting.scopes(Book.MAIN).stream().filter(Scope::gym).map(Scope::id).findFirst()
                .orElseGet(() -> insertRow(Book.MAIN, AccountingService.GYM_SCOPE, true));
    }

    public void reorder(Long bookId, List<Long> ids) {
        Book book = accounting.book(bookId);
        List<Long> wanted = AccountingService.order(ids, added(book).stream().map(Scope::id).toList(), "Ordre des rattachements incorrect");
        changeLog.record(book.prefix() + "nouvel ordre des rattachements", () -> accounting.renumber("accounting_scopes", wanted));
    }

    /** Seulement un rattachement qu'aucune écriture ne porte, quel que soit son exercice. */
    public void delete(Long bookId, long id) {
        Book book = accounting.book(bookId);
        Scope existing = added(book, id);
        changeLog.record(book.prefix() + "suppression du rattachement « " + existing.name() + " »", () -> {
            Scope current = added(book, id);
            Integer used = jdbc.queryForObject("SELECT COUNT(*) FROM accounting_entries WHERE scope_id = ?", Integer.class, id);
            if (used != null && used > 0) {
                throw new IllegalArgumentException(used == 1 ? "Ce rattachement est porté par 1 écriture : changez-la d'abord"
                        : "Ce rattachement est porté par " + used + " écritures : changez-les d'abord");
            }
            if (current.tracked() && current.opening().signum() != 0) {
                accounting.requireOpeningsFree(book, "Ce rattachement a un solde de départ, montré dans l'exercice clos « %s » : il ne se "
                        + "supprime plus. Retirez d'abord le suivi de son solde");
            }
            jdbc.update("DELETE FROM accounting_scopes WHERE id = ?", id);
        });
    }

    /**
     * Suivi du solde et solde de départ. Comme celui d'un compte, le solde de départ entre dans les soldes de tous les
     * exercices : il ne bouge plus dès que l'un d'eux est clos. Le suivi, lui, se met et se retire toujours.
     */
    private void track(Book book, Scope current, ScopePayload payload) {
        boolean tracked = payload == null || payload.tracked() == null ? current.tracked() : payload.tracked();
        BigDecimal opening = AccountingService.balance(payload == null ? null : payload.openingBalance(), current.opening());
        jdbc.update("UPDATE accounting_scopes SET tracked = ? WHERE id = ? AND tracked <> ?", tracked, current.id(), tracked);
        // Rechiffré seulement s'il change : un chiffrement donne chaque fois une autre valeur, que l'Historique prendrait
        // pour une modification
        if (opening.compareTo(current.opening()) != 0) {
            accounting.requireOpeningsFree(book, FROZEN);
            jdbc.update("UPDATE accounting_scopes SET opening_enc = ? WHERE id = ?", cipher.encryptRequired(opening.toPlainString()), current.id());
        }
    }

    /** Ajoute la ligne d'un rattachement (à appeler dans une action de l'Historique, contrôles faits) ; rend son identifiant. */
    long insertRow(Book book, String name, boolean gym) {
        return accounting.insert("INSERT INTO accounting_scopes (name, display_order, book_id, gym, tracked, created_at, created_by) "
                        + "VALUES (?, ?, ?, ?, FALSE, ?, ?)", name, gym ? 0 : accounting.nextOrder("accounting_scopes", book), book.column(), gym,
                AccountingService.now(), accounting.actor());
    }

    /** Rattachements ajoutés d'une comptabilité (sans la ligne de la « Section Gym »), dans l'ordre choisi. */
    private List<Scope> added(Book book) {
        return accounting.scopes(book).stream().filter(s -> !s.gym()).toList();
    }

    private Scope added(Book book, long id) {
        return added(book).stream().filter(s -> s.id() == id).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Rattachement introuvable"));
    }

    /** Nom d'un rattachement ajouté : jamais celui d'un rattachement d'origine. */
    private static String scopeName(String raw) {
        String name = AccountingService.name(raw, "Le nom du rattachement est obligatoire");
        if (name.equalsIgnoreCase(AccountingService.GYM_SCOPE) || name.equalsIgnoreCase(AccountingService.GENERAL_SCOPE)) {
            throw new IllegalArgumentException("« " + name + " » est un rattachement d'origine : choisissez un autre nom");
        }
        return name;
    }
}
