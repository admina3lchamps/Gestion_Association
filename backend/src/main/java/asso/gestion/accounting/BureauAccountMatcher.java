package asso.gestion.accounting;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiPredicate;

/**
 * Rapproche chaque membre du bureau (fiche adhérent : prénom, nom, adresse) du compte Microsoft 365 qui est le sien,
 * pour régler son droit de modifier la comptabilité depuis Administration › Bureau.
 * <p>
 * Règles, dans l'ordre ; la première qui désigne un compte et un seul l'emporte, une règle qui en désigne plusieurs
 * arrête la recherche (ambiguïté) :
 * <ol>
 *   <li>l'adresse de la fiche est l'identifiant du compte ;</li>
 *   <li>le compte est relié par un administrateur à un membre du planning dont le nom est celui de la fiche — le
 *       planning ne porte souvent que le prénom (« Clarisse »), parfois l'initiale du nom (« Clarisse D. ») ;</li>
 *   <li>le nom du compte (Microsoft 365, ou celui choisi par un administrateur) est « Prénom Nom » ou « Nom Prénom ».</li>
 * </ol>
 * Un compte retenu pour plusieurs fiches n'est attribué à aucune.
 */
final class BureauAccountMatcher {

    record Member(long id, String firstName, String lastName, String email) {}

    record AccountNames(String username, String linkedMember, List<String> names) {}

    private BureauAccountMatcher() {}

    /** Fiche (id) → identifiant du compte retenu. */
    static Map<Long, String> match(List<Member> team, List<AccountNames> accounts) {
        Map<Long, String> found = new HashMap<>();
        Map<String, Integer> uses = new HashMap<>();
        for (Member member : team) {
            String username = matchOne(member, accounts);
            if (username != null) {
                found.put(member.id(), username);
                uses.merge(username, 1, Integer::sum);
            }
        }
        found.values().removeIf(username -> uses.get(username) > 1);
        return found;
    }

    private static String matchOne(Member member, List<AccountNames> accounts) {
        List<BiPredicate<Member, AccountNames>> rules = List.of(
                (m, a) -> !email(m.email()).isEmpty() && email(m.email()).equals(email(a.username())),
                (m, a) -> sameMember(a.linkedMember(), m),
                (m, a) -> a.names().stream().filter(Objects::nonNull).anyMatch(name -> sameFullName(name, m)));
        for (BiPredicate<Member, AccountNames> rule : rules) {
            List<String> hits = new ArrayList<>();
            for (AccountNames account : accounts) {
                if (rule.test(member, account)) {
                    hits.add(account.username());
                }
            }
            if (hits.size() == 1) {
                return hits.get(0);
            }
            if (hits.size() > 1) {
                return null;
            }
        }
        return null;
    }

    /** Nom de membre du planning : nom complet, prénom seul, ou prénom suivi du début du nom (« Clarisse D. »). */
    private static boolean sameMember(String linkedMember, Member member) {
        String linked = normalize(linkedMember);
        String first = normalize(member.firstName());
        if (linked.isEmpty()) {
            return false;
        }
        String full = normalize(join(member.firstName(), member.lastName()));
        return sameFullName(linkedMember, member) || linked.equals(first)
                || (!first.isEmpty() && linked.startsWith(first + " ") && full.startsWith(linked));
    }

    private static boolean sameFullName(String name, Member member) {
        String value = normalize(name);
        return !value.isEmpty() && (value.equals(normalize(join(member.firstName(), member.lastName())))
                || value.equals(normalize(join(member.lastName(), member.firstName()))));
    }

    private static String join(String a, String b) {
        return (a == null ? "" : a) + " " + (b == null ? "" : b);
    }

    private static String email(String value) {
        return value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
    }

    /** Sans accents, ni majuscules, ni points ; tirets et espaces multiples ramenés à une espace. */
    static String normalize(String value) {
        if (value == null) {
            return "";
        }
        return Normalizer.normalize(value, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT).replace(".", "").replaceAll("[\\s-]+", " ").strip();
    }
}
