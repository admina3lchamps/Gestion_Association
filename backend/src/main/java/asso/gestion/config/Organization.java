package asso.gestion.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Identité de l'association qui utilise l'application : ce que ses membres lisent dans l'interface, les e-mails, le
 * manifeste de l'application installable et les pages servies sans Angular.
 * <p>
 * Chaque valeur vient, par priorité, du réglage des administrateurs (Administration › Identité, « Identité de
 * l'association » : {@link OrganizationStore}), sinon de la configuration, sinon d'une valeur neutre :
 * <ul>
 *   <li>{@code asso.org.name} ({@code ORG_NAME}) : nom complet, par défaut « Mon association » ;</li>
 *   <li>{@code asso.org.short-name} ({@code ORG_SHORT_NAME}) : sigle, par défaut « Asso » ;</li>
 *   <li>{@code asso.org.app-name} ({@code ORG_APP_NAME}) : nom de l'application, par défaut le sigle ;</li>
 *   <li>{@code asso.org.since} ({@code ORG_SINCE}) : année de création affichée dans « À propos » ; vide ou absente =
 *       non affichée (les administrateurs peuvent aussi la masquer) ;</li>
 *   <li>{@code asso.org.welcome} ({@code ORG_WELCOME}) : texte d'accueil, par défaut « &lt;nom complet&gt;. Bienvenue ! » ;</li>
 *   <li>logo : celui de l'application, ou celui choisi par les administrateurs ({@link OrganizationLogo},
 *       {@link #logoVersion()} : 0 = logo par défaut) ;</li>
 *   <li>boîte d'envoi des e-mails ({@code asso.mail.sender}) et domaine des comptes ({@code asso.security.tenant-domain}),
 *       cités dans quelques textes : configuration seulement, sans valeur par défaut (le démarrage les exige :
 *       {@link RequiredSettings}).</li>
 * </ul>
 * Une valeur vide ou absente passe à la suivante.
 * <p>
 * Les réglages des administrateurs s'appliquent sans redémarrage : ils sont relus en base au plus toutes les
 * {@value #REFRESH_SECONDS} secondes (plusieurs serveurs peuvent tourner), et tout de suite sur le serveur qui les
 * enregistre ({@link #refresh()}). L'interface reçoit l'identité avec les réglages ({@code GET /api/settings}, champ
 * {@code organization}).
 * <p>
 * <b>Toujours échapper</b> ces valeurs là où elles sont placées dans du HTML (e-mails, pages) : rien ne garantit
 * qu'elles ne contiennent ni {@code <} ni {@code &}. Le nom complet ne se place jamais derrière un article écrit en dur
 * (« de l'… ») : écrire « l'association » devant, ou le nom seul.
 */
@Component
public class Organization {

    private static final Logger log = LoggerFactory.getLogger(Organization.class);

    static final String DEFAULT_NAME = "Mon association";
    static final String DEFAULT_SHORT_NAME = "Asso";
    /** Texte d'accueil par défaut : le nom complet suivi de ces mots. */
    private static final String WELCOME_SUFFIX = ". Bienvenue !";
    /** Longueurs maximales des textes choisis par les administrateurs (une valeur plus longue lue en base est coupée). */
    public static final int MAX_NAME = 120;
    public static final int MAX_SHORT_NAME = 30;
    public static final int MAX_APP_NAME = 60;
    public static final int MAX_WELCOME = 200;
    /** Durée pendant laquelle les réglages lus en base sont gardés en mémoire. */
    static final int REFRESH_SECONDS = 5;

    /**
     * Identité transmise à l'interface (noms des composants = champs JSON) ; {@code since} nul : année non affichée ;
     * {@code logoVersion} : numéro du logo choisi par les administrateurs, 0 = logo par défaut.
     */
    public record View(String name, String shortName, String appName, Integer since, String mailSender, String tenantDomain,
                       String welcome, long logoVersion) {

        /** Identité sans texte d'accueil propre ni logo choisi. */
        public View(String name, String shortName, String appName, Integer since, String mailSender, String tenantDomain) {
            this(name, shortName, appName, since, mailSender, tenantDomain, name + WELCOME_SUFFIX, 0);
        }
    }

    /**
     * Valeurs de la configuration, montrées aux administrateurs comme celles qui s'appliquent à un champ laissé vide ;
     * {@code appName} et {@code welcome} vides : ils suivent le sigle et le nom.
     */
    public record Configured(String name, String shortName, String appName, Integer since, String welcome) {}

    /**
     * Réglages des administrateurs, tels qu'enregistrés (texte vide : pas de réglage) ; {@code logoVersion} 0 : pas de
     * logo choisi, sinon ses dimensions.
     */
    public record Custom(String name, String shortName, String appName, String since, boolean sinceHidden, String welcome,
                         long logoVersion, int logoWidth, int logoHeight) {

        public static final Custom NONE = new Custom("", "", "", "", false, "", 0, 0, 0);
    }

    /** D'où viennent les réglages des administrateurs (la base : {@link OrganizationStore}). */
    public interface Source {
        Custom read();
    }

    /** Réglages lus, identité qui en résulte et moment de la lecture. */
    private record Snapshot(Custom custom, View view, long readAtNanos) {}

    private final Configured configured;
    private final String mailSender;
    private final String tenantDomain;
    private final Source source;
    private volatile Snapshot snapshot;

    @Autowired
    public Organization(@Value("${asso.org.name:}") String name, @Value("${asso.org.short-name:}") String shortName,
                        @Value("${asso.org.app-name:}") String appName, @Value("${asso.org.since:}") String since,
                        @Value("${asso.org.welcome:}") String welcome,
                        @Value("${asso.mail.sender:}") String mailSender,
                        @Value("${asso.security.tenant-domain:}") String tenantDomain,
                        ObjectProvider<OrganizationStore> store) {
        this(name, shortName, appName, since, welcome, mailSender, tenantDomain, store.getIfAvailable());
    }

    /** Identité de la configuration seule, sans réglage des administrateurs (tests, textes construits sans base). */
    public Organization(String name, String shortName, String appName, String since, String mailSender, String tenantDomain) {
        this(name, shortName, appName, since, "", mailSender, tenantDomain, (Source) null);
    }

    /** @param source réglages des administrateurs ; null : la configuration seule */
    public Organization(String name, String shortName, String appName, String since, String welcome, String mailSender,
                        String tenantDomain, Source source) {
        this.configured = new Configured(orDefault(name, DEFAULT_NAME), orDefault(shortName, DEFAULT_SHORT_NAME), line(appName),
                year(since, "ORG_SINCE"), line(welcome));
        this.mailSender = line(mailSender);
        this.tenantDomain = line(tenantDomain);
        this.source = source;
        this.snapshot = source == null ? new Snapshot(Custom.NONE, view(Custom.NONE), 0) : null;
    }

    /** Identité par défaut (« Mon association », « Asso »), pour ce qui est construit sans configuration. */
    public static Organization defaults() {
        return new Organization("", "", "", "", "", "");
    }

    /** Nom complet : « Mon association ». */
    public String name() {
        return view().name();
    }

    /** Sigle : « Asso ». */
    public String shortName() {
        return view().shortName();
    }

    /** Nom de l'application : « Asso » (le sigle, sauf réglage). */
    public String appName() {
        return view().appName();
    }

    /** Année de création, ou null si elle ne doit pas être affichée. */
    public Integer since() {
        return view().since();
    }

    /** Texte d'accueil : « Mon association. Bienvenue ! » (le nom complet suivi de « Bienvenue ! », sauf réglage). */
    public String welcome() {
        return view().welcome();
    }

    /** Boîte d'envoi des e-mails de l'application. */
    public String mailSender() {
        return mailSender;
    }

    /** Domaine des comptes Microsoft 365 de l'association. */
    public String tenantDomain() {
        return tenantDomain;
    }

    /** Sigle utilisable dans un nom de fichier (caractères refusés par les systèmes de fichiers remplacés). */
    public String fileLabel() {
        String label = shortName().replaceAll("[\\\\/:*?\"<>|]", "-").strip();
        return label.isEmpty() ? DEFAULT_SHORT_NAME : label;
    }

    /** Nom et sigle par défaut : les pages statiques, écrites avec eux, sont servies telles quelles. */
    public boolean isDefault() {
        View view = view();
        return view.name().equals(DEFAULT_NAME) && view.shortName().equals(DEFAULT_SHORT_NAME);
    }

    /** Numéro du logo choisi par les administrateurs (paramètre « v » des adresses d'images) ; 0 : logo par défaut. */
    public long logoVersion() {
        return view().logoVersion();
    }

    public View view() {
        return current().view();
    }

    /** Valeurs de la configuration (celles d'un champ que les administrateurs laissent vide). */
    public Configured configured() {
        return configured;
    }

    /** Réglages des administrateurs en vigueur. */
    public Custom custom() {
        return current().custom();
    }

    /** Les administrateurs ont réglé un texte ou choisi un logo. */
    public boolean customized() {
        Custom custom = custom();
        return custom.logoVersion() != 0 || custom.sinceHidden()
                || !(custom.name() + custom.shortName() + custom.appName() + custom.since() + custom.welcome()).isEmpty();
    }

    /** Relit tout de suite les réglages des administrateurs (après leur enregistrement, ou l'import d'une sauvegarde). */
    public void refresh() {
        if (source != null) {
            load(true);
        }
    }

    private Snapshot current() {
        Snapshot current = snapshot;
        if (source != null && !fresh(current)) {
            current = load(false);
        }
        return current;
    }

    private static boolean fresh(Snapshot s) {
        return s != null && System.nanoTime() - s.readAtNanos() <= REFRESH_SECONDS * 1_000_000_000L;
    }

    /** Lit les réglages ; base inaccessible : les derniers réglages lus restent en vigueur (à défaut, la configuration). */
    private synchronized Snapshot load(boolean force) {
        Snapshot previous = snapshot;
        if (!force && fresh(previous)) {
            // Un autre fil d'exécution vient de les relire
            return previous;
        }
        Custom custom;
        try {
            custom = clean(source.read());
        } catch (RuntimeException e) {
            log.warn("Identité de l'association : réglages des administrateurs illisibles ({}), "
                    + (previous == null ? "configuration appliquée" : "derniers réglages lus conservés"), e.toString());
            custom = previous == null ? Custom.NONE : previous.custom();
        }
        Snapshot loaded = new Snapshot(custom, view(custom), System.nanoTime());
        snapshot = loaded;
        return loaded;
    }

    /** Réglages lus en base ramenés à ce qu'accepte leur saisie : une ligne, longueur bornée, année valide. */
    private static Custom clean(Custom raw) {
        if (raw == null) {
            return Custom.NONE;
        }
        String since = line(raw.since());
        return new Custom(cut(raw.name(), MAX_NAME), cut(raw.shortName(), MAX_SHORT_NAME), cut(raw.appName(), MAX_APP_NAME),
                isYear(since) ? since : "", raw.sinceHidden(), cut(raw.welcome(), MAX_WELCOME),
                raw.logoVersion(), raw.logoWidth(), raw.logoHeight());
    }

    /** Réglage des administrateurs, sinon configuration, sinon valeur qui découle du sigle ou du nom. */
    private View view(Custom custom) {
        String name = custom.name().isEmpty() ? configured.name() : custom.name();
        String sigle = custom.shortName().isEmpty() ? configured.shortName() : custom.shortName();
        String appName = !custom.appName().isEmpty() ? custom.appName() : !configured.appName().isEmpty() ? configured.appName() : sigle;
        Integer since = custom.sinceHidden() ? null : custom.since().isEmpty() ? configured.since() : Integer.valueOf(custom.since());
        String welcome = !custom.welcome().isEmpty() ? custom.welcome()
                : !configured.welcome().isEmpty() ? configured.welcome() : name + WELCOME_SUFFIX;
        return new View(name, sigle, appName, since, mailSender, tenantDomain, welcome, custom.logoVersion());
    }

    /** Texte sur une seule ligne, sans caractère de contrôle ; absent : vide. */
    public static String line(String value) {
        return value == null ? "" : value.replaceAll("[\\s\\p{Cntrl}\\p{Zl}\\p{Zp}]+", " ").strip();
    }

    private static String cut(String value, int max) {
        String text = line(value);
        return text.length() > max ? text.substring(0, max).strip() : text;
    }

    /** Texte sur une seule ligne ; vide ou absent : la valeur par défaut. */
    private static String orDefault(String value, String byDefault) {
        String text = line(value);
        return text.isEmpty() ? byDefault : text;
    }

    /** Année sur quatre chiffres (« 1986 ») ? */
    public static boolean isYear(String text) {
        return text != null && text.matches("[1-9]\\d{3}");
    }

    private static Integer year(String value, String origin) {
        String text = value == null ? "" : value.strip();
        if (text.isEmpty()) {
            return null;
        }
        if (!isYear(text)) {
            log.warn("{} : « {} » n'est pas une année (ex. 1986) : elle n'est pas affichée dans « À propos »", origin, text);
            return null;
        }
        return Integer.valueOf(text);
    }
}
