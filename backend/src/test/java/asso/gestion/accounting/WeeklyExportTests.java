package asso.gestion.accounting;

import asso.gestion.accounting.InMemoryExportArchive.Step;
import asso.gestion.config.AppEnvironment;
import asso.gestion.mail.MailSender;
import asso.gestion.security.Roles;
import asso.gestion.settings.SettingsService;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.config.CronTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Export planifié de la comptabilité dans SharePoint : à 1 h, chaque samedi — ou chaque jour, ou le 1er du mois,
 * au choix des administrateurs —, le classeur complet (« Tout exporter ») est déposé dans le dossier réservé, pour
 * les administrateurs. Le dossier est ici un double en mémoire
 * ({@link InMemoryExportArchive}) ; le dépôt réel dans SharePoint est vérifié par {@code SharePointReceiptStoreTests}.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import({InMemoryReceiptStore.Config.class, InMemoryExportArchive.Config.class, WeeklyExportTests.Config.class})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@ExtendWith(OutputCaptureExtension.class)
class WeeklyExportTests extends AccountingTestSupport {

    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final String EXPORT = "/api/backup/accounting-export";
    private static final String SATURDAY = "comptabilite-complete-2026-12-05.xlsx";
    private static final String REPORT_TITLE = "Export de la comptabilité dans SharePoint";
    private static final String FREQUENCY = "accounting_export_frequency";

    /** Horloge réglable (heure de Paris) ; au départ : samedi 5 décembre 2026, 1 h. */
    static class TestClock extends Clock {
        volatile LocalDateTime now = LocalDateTime.of(2026, 12, 5, 1, 0);

        @Override public ZoneId getZone() { return PARIS; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now.atZone(PARIS).toInstant(); }
    }

    static class RecordingMailSender implements MailSender {
        final List<String> html = new CopyOnWriteArrayList<>();

        @Override
        public void send(String to, String subject, String body) {
            html.add(body);
        }

        @Override
        public void sendToMany(List<String> bcc, String subject, String body, String replyTo, List<Attachment> attachments) {
            html.add(body);
        }
    }

    @TestConfiguration
    static class Config {
        @Bean
        TestClock testClock() {
            return new TestClock();
        }

        @Bean
        @Primary
        RecordingMailSender recordingMailSender() {
            return new RecordingMailSender();
        }
    }

    @Autowired private WeeklyExportService exports;
    @Autowired private AccountingService accounting;
    @Autowired private AccountingExportService workbooks;
    @Autowired private InMemoryExportArchive archive;
    @Autowired private SettingsService settings;
    @Autowired private ObjectProvider<Clock> clocks;
    @Autowired private TestClock clock;
    @Autowired private RecordingMailSender mails;
    @Autowired private Environment environment;

    private String setting(String key) {
        return jdbc.queryForList("SELECT setting_value FROM app_settings WHERE setting_key = ?", String.class, key)
                .stream().findFirst().orElse(null);
    }

    private ResultActions exportNow() throws Exception {
        return mvc.perform(post(EXPORT).with(admin()).with(csrf()));
    }

    private String message(ResultActions refused) throws Exception {
        return json.readTree(refused.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8)).get("message").asText();
    }

    /** Le rapport hebdomadaire des administrateurs, envoyé maintenant. */
    private String report() throws Exception {
        mvc.perform(post("/api/admin/report/run").with(admin()).with(csrf())).andExpect(status().isOk());
        return mails.html.get(mails.html.size() - 1);
    }

    private static List<String> sheets(byte[] workbook) throws IOException {
        try (XSSFWorkbook book = new XSSFWorkbook(new ByteArrayInputStream(workbook))) {
            List<String> names = new ArrayList<>();
            book.forEach(sheet -> names.add(sheet.getSheetName()));
            return names;
        }
    }

    /** Textes de toutes les cellules d'une feuille du classeur. */
    private static List<String> texts(byte[] workbook, String sheet) throws IOException {
        try (XSSFWorkbook book = new XSSFWorkbook(new ByteArrayInputStream(workbook))) {
            List<String> texts = new ArrayList<>();
            for (Row row : book.getSheet(sheet)) {
                for (Cell cell : row) {
                    if (cell.getCellType() == CellType.STRING) {
                        texts.add(cell.getStringCellValue());
                    }
                }
            }
            return texts;
        }
    }

    /** Douze exports déjà dans le dossier : un par samedi, du 12 septembre au 28 novembre 2026. */
    private List<String> plantTwelveSaturdays() {
        List<String> names = new ArrayList<>();
        for (LocalDate day = LocalDate.of(2026, 9, 12); names.size() < 12; day = day.plusWeeks(1)) {
            names.add("comptabilite-complete-" + day + ".xlsx");
        }
        names.forEach(archive::plant);
        return names;
    }

    @Test
    void everySaturdayTheFullWorkbookIsDepositedOnceAndTheTwelveMostRecentAreKept(CapturedOutput output) throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        openExercise(day(30));
        add(entry("INCOME", day(20), courant, "500.00", "Subvention"));
        long kermesse = createBook("Kermesse");
        long caisse = accountId(defaultsIn(kermesse), "Compte courant");
        openExerciseIn(kermesse, day(30));
        addIn(kermesse, entry("INCOME", day(10), caisse, "75.00", "Buvette"));

        // Le moment : chaque nuit à 1 h, heure de Paris (déclaration du planificateur, sans réglage du serveur) ; c'est
        // le service qui retient les jours de la fréquence choisie — chaque semaine, sans choix : le samedi
        Scheduled schedule = WeeklyExportScheduler.class.getDeclaredMethod("exportToSharePoint").getAnnotation(Scheduled.class);
        assertNotNull(schedule, "passage planifié déclaré");
        assertEquals("Europe/Paris", schedule.zone());
        CronExpression cron = CronExpression.parse(environment.resolveRequiredPlaceholders(schedule.cron()));
        ZonedDateTime first = cron.next(ZonedDateTime.of(2026, 12, 2, 18, 0, 0, 0, PARIS));
        assertEquals(ZonedDateTime.of(2026, 12, 3, 1, 0, 0, 0, PARIS), first);
        assertEquals(ZonedDateTime.of(2026, 12, 4, 1, 0, 0, 0, PARIS), cron.next(first));
        clock.now = LocalDateTime.of(2026, 12, 4, 1, 0);
        exports.runScheduled();
        assertEquals(0, archive.attempts(), "vendredi : rien en hebdomadaire");
        assertNull(setting(SettingsService.ACCOUNTING_EXPORT_RUN_DAY), "un jour qui n'est pas dû ne prend pas le passage");
        clock.now = LocalDateTime.of(2026, 12, 5, 1, 0);

        // Samedi 5 décembre, 1 h : le classeur complet, toutes comptabilités confondues, sous le nom du jour
        int history = count("change_log");
        exports.runScheduled();
        assertEquals(List.of(SATURDAY), archive.names());
        List<String> journal = texts(archive.content(SATURDAY), "Journal");
        assertTrue(journal.contains("Subvention") && journal.contains("Buvette"), journal.toString());
        assertEquals(sheets(excel(post(URL + "/export").param("all", "true"))), sheets(archive.content(SATURDAY)),
                "le classeur de « Tout exporter »");
        assertEquals(history, count("change_log"), "un export ne modifie rien : rien dans l'Historique");

        // Le bureau, à qui la comptabilité est ouverte : il la lit, mais l'export est celui des administrateurs — ni
        // son état, ni le dépôt (le refus ne tient pas à une comptabilité fermée)
        mvc.perform(get(URL).with(bureau())).andExpect(status().isOk());
        mvc.perform(get(EXPORT).with(bureau())).andExpect(status().isForbidden());
        mvc.perform(post(EXPORT).with(bureau()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(get(EXPORT).with(membre())).andExpect(status().isForbidden());
        mvc.perform(post(EXPORT).with(membre()).with(csrf())).andExpect(status().isForbidden());
        assertEquals(1, archive.attempts(), "rien n'a été déposé par le bureau");

        // État, pour les administrateurs
        mvc.perform(get(EXPORT).with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(true))
                .andExpect(jsonPath("$.weekly").value(true))
                .andExpect(jsonPath("$.frequency").value("WEEKLY"))
                .andExpect(jsonPath("$.folder").value("Sauvegardes_Application/Comptabilite/Exports"))
                .andExpect(jsonPath("$.library").value("Documents"))
                .andExpect(jsonPath("$.keep").value(12))
                .andExpect(jsonPath("$.lastSuccessAt").value("2026-12-05T01:00:00"))
                .andExpect(jsonPath("$.lastFile").value(SATURDAY))
                .andExpect(jsonPath("$.lastErrorAt").doesNotExist())
                .andExpect(jsonPath("$.lastError").doesNotExist());

        // Second passage planifié le même jour (redémarrage, autre serveur) : rien n'est refait
        exports.runScheduled();
        assertEquals(1, archive.attempts());

        // « Exporter maintenant » le même jour : le fichier du jour est remplacé par le classeur à jour
        add(entry("INCOME", day(5), courant, "40.00", "Don"));
        clock.now = LocalDateTime.of(2026, 12, 5, 18, 0);
        exportNow().andExpect(status().isOk())
                .andExpect(jsonPath("$.lastSuccessAt").value("2026-12-05T18:00:00"))
                .andExpect(jsonPath("$.lastFile").value(SATURDAY));
        assertEquals(List.of(SATURDAY), archive.names());
        assertTrue(texts(archive.content(SATURDAY), "Journal").contains("Don"));

        // Conservation : douze exports gardés. Avec celui du samedi suivant, le plus ancien des treize est retiré ; un
        // fichier qui ne porte pas exactement le nom d'un export (déposé à la main, renommé) n'est jamais touché
        archive.clear();
        List<String> older = plantTwelveSaturdays();
        List<String> others = List.of("notes.txt", "comptabilite-complete-2026-09-05.xlsx.bak", "COMPTABILITE-complete-2026-09-05.XLSX",
                "comptabilite-complete-20260905.xlsx", "comptabilite-complete-2026-09-05 1.xlsx", "comptabilite-kermesse-2026-09-05.xlsx");
        others.forEach(archive::plant);
        clock.now = LocalDateTime.of(2026, 12, 12, 1, 0);
        exports.runScheduled();
        List<String> kept = archive.names();
        assertFalse(kept.contains(older.get(0)), kept.toString());
        assertTrue(kept.containsAll(older.subList(1, 12)), kept.toString());
        assertTrue(kept.contains("comptabilite-complete-2026-12-12.xlsx"), kept.toString());
        assertTrue(kept.containsAll(others), kept.toString());
        assertEquals(12 + others.size(), kept.size(), kept.toString());

        // Deux serveurs au même instant : celui qui n'a pas pris le passage du jour ne dépose rien
        clock.now = LocalDateTime.of(2026, 12, 19, 1, 0);
        assertTrue(settings.claimAccountingExportRun(LocalDate.of(2026, 12, 19)), "l'autre serveur prend le passage");
        assertFalse(settings.claimAccountingExportRun(LocalDate.of(2026, 12, 19)));
        int attempts = archive.attempts();
        exports.runScheduled();
        assertEquals(attempts, archive.attempts());

        // Environnement de développement : rien de planifié ; le bouton, lui, y dépose (dans son propre dossier : voir
        // SharePointReceiptStoreTests)
        WeeklyExportService dev = new WeeklyExportService(accounting, workbooks, archive, settings, new AppEnvironment("dev"), clocks, 12);
        assertFalse(dev.status().weekly());
        clock.now = LocalDateTime.of(2026, 12, 26, 1, 0);
        dev.runScheduled();
        assertEquals(attempts, archive.attempts());
        dev.exportNow();
        assertTrue(archive.names().contains("comptabilite-complete-2026-12-26.xlsx"), archive.names().toString());

        // Serveur à l'heure universelle (conteneur), un vendredi d'été à 23 h : à Paris, c'est le samedi à 1 h — le
        // classeur et l'état portent la date et l'heure de Paris
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("horloge", Clock.fixed(Instant.parse("2026-07-03T23:00:00Z"), ZoneOffset.UTC));
        WeeklyExportService summer = new WeeklyExportService(accounting, workbooks, archive, settings, new AppEnvironment("prod"),
                beans.getBeanProvider(Clock.class), 12);
        assertEquals("comptabilite-complete-2026-07-04.xlsx", summer.exportNow().lastFile());
        assertEquals("2026-07-04T01:00:00", summer.status().lastSuccessAt());

        // Le journal du serveur dit le dépôt, jamais ce que le classeur contient
        assertTrue(output.getAll().contains("Export de la comptabilité « " + SATURDAY + " » déposé"), "dépôt journalisé");
        assertFalse(output.getAll().contains("Subvention") || output.getAll().contains("Buvette"), "le contenu du classeur n'est jamais journalisé");
    }

    @Test
    void aFailureIsRecordedShownAndReportedAndTheNextSaturdayRunsNormally() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        openExercise(day(30));
        add(entry("INCOME", day(20), courant, "500.00", "Subvention"));

        // Rapport des administrateurs alors que l'export est attendu et que rien n'a encore été déposé (mise en service
        // entre un samedi et le lundi, planification coupée, passage interrompu) : il le dit, sans parler d'erreur —
        // un export qui ne se ferait jamais ne reste pas silencieux
        clock.now = LocalDateTime.of(2026, 11, 30, 7, 30);
        String before = report();
        assertTrue(before.contains(REPORT_TITLE), before);
        assertTrue(before.contains("Aucun export n'a encore été déposé."), before);
        assertTrue(before.contains("Le passage planifié n'a pas encore eu lieu, ou n'a pas abouti."), before);
        assertFalse(before.contains("Dernière erreur"), before);
        clock.now = LocalDateTime.of(2026, 12, 5, 1, 0);

        // Samedi, SharePoint en panne : le planificateur ne lève rien, l'erreur est gardée
        String overloaded = "SharePoint est momentanément surchargé, réessayez dans quelques instants";
        archive.failNext(Step.PUT, new ExportArchiveException(overloaded));
        assertDoesNotThrow(() -> exports.runScheduled());
        SettingsService.DepositState state = settings.accountingExportState();
        assertNull(state.lastSuccessAt());
        assertEquals(LocalDateTime.of(2026, 12, 5, 1, 0), state.lastErrorAt());
        assertEquals(overloaded, state.lastError());
        assertTrue(archive.names().isEmpty(), archive.names().toString());
        mvc.perform(get(EXPORT).with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastSuccessAt").doesNotExist())
                .andExpect(jsonPath("$.lastErrorAt").value("2026-12-05T01:00:00"))
                .andExpect(jsonPath("$.lastError").value(overloaded));
        // Le passage du jour est pris : pas de nouvel essai ce jour-là, par ce serveur ni par un autre
        exports.runScheduled();
        assertEquals(1, archive.attempts());

        // Bouton, erreur que l'application n'attend pas : 502 et une phrase de l'application, jamais le détail
        archive.failNext(Step.PUT, new IllegalStateException("détail interne : Subvention 500,00"));
        clock.now = LocalDateTime.of(2026, 12, 5, 9, 0);
        String unexpected = message(exportNow().andExpect(status().isBadGateway()));
        assertEquals("Erreur inattendue pendant l'export de la comptabilité (détail dans le journal du serveur)", unexpected);
        assertEquals(unexpected, settings.accountingExportState().lastError());
        assertEquals(clock.now, settings.accountingExportState().lastErrorAt());

        // Rapport du lundi aux administrateurs : aucun export n'a réussi, la dernière erreur est rappelée
        clock.now = LocalDateTime.of(2026, 12, 7, 7, 30);
        String monday = report();
        assertTrue(monday.contains(REPORT_TITLE), monday);
        assertTrue(monday.contains("Aucun export n'a encore réussi"), monday);
        assertTrue(monday.contains("détail dans le journal du serveur"), monday);

        // Le samedi suivant, le passage se fait normalement ; le ménage qui échoue ne fait pas échouer l'export
        plantTwelveSaturdays();
        archive.failNext(Step.LIST, new ExportArchiveException("SharePoint est injoignable pour le moment, réessayez plus tard"));
        clock.now = LocalDateTime.of(2026, 12, 12, 1, 0);
        assertDoesNotThrow(() -> exports.runScheduled());
        state = settings.accountingExportState();
        assertEquals("comptabilite-complete-2026-12-12.xlsx", state.lastFile());
        assertEquals(LocalDateTime.of(2026, 12, 12, 1, 0), state.lastSuccessAt());
        assertEquals(LocalDateTime.of(2026, 12, 5, 9, 0), state.lastErrorAt(), "un ménage en échec n'est pas une erreur de l'export");
        assertEquals(13, archive.names().size());
        // Un fichier que SharePoint refuse de retirer (verrouillé) reste ; il partira au dépôt suivant
        archive.failNext(Step.DELETE, new ExportArchiveException("Élément verrouillé dans SharePoint (en cours de modification ?)"));
        clock.now = LocalDateTime.of(2026, 12, 12, 10, 0);
        exportNow().andExpect(status().isOk()).andExpect(jsonPath("$.lastSuccessAt").value("2026-12-12T10:00:00"));
        assertEquals(13, archive.names().size());
        clock.now = LocalDateTime.of(2026, 12, 12, 11, 0);
        exportNow().andExpect(status().isOk());
        assertEquals(12, archive.names().size());
        assertFalse(archive.names().contains("comptabilite-complete-2026-09-12.xlsx"), archive.names().toString());

        // Réussite récente : plus d'avertissement ; plus de huit jours sans réussite (un samedi manqué) : il revient,
        // sans l'erreur d'avant la dernière réussite
        clock.now = LocalDateTime.of(2026, 12, 14, 7, 30);
        assertFalse(report().contains(REPORT_TITLE));
        clock.now = LocalDateTime.of(2026, 12, 21, 7, 30);
        String late = report();
        assertTrue(late.contains(REPORT_TITLE), late);
        assertTrue(late.contains("Aucun export n'a réussi depuis le 12/12/2026 (plus de 8 jours)."), late);
        assertFalse(late.contains("détail dans le journal du serveur"), late);
        // Dernier essai en échec alors qu'un export a réussi il y a moins de huit jours (« Exporter maintenant » en
        // semaine, puis un samedi en panne) : signalé dès le lundi, avec l'erreur — sans attendre huit jours de plus
        clock.now = LocalDateTime.of(2026, 12, 23, 10, 0);
        exportNow().andExpect(status().isOk());
        archive.failNext(Step.PUT, new ExportArchiveException(overloaded));
        clock.now = LocalDateTime.of(2026, 12, 26, 1, 0);
        exports.runScheduled();
        assertEquals(LocalDateTime.of(2026, 12, 26, 1, 0), settings.accountingExportState().lastErrorAt());
        clock.now = LocalDateTime.of(2026, 12, 28, 7, 30);
        String failed = report();
        assertTrue(failed.contains(REPORT_TITLE), failed);
        assertTrue(failed.contains("Aucun export n'a réussi depuis le 23/12/2026."), failed);
        assertTrue(failed.contains("Dernière erreur : " + overloaded), failed);
        assertFalse(failed.contains("plus de 8 jours"), failed);
        // Export hebdomadaire désactivé par un administrateur : rien n'est attendu, donc pas d'avertissement
        settings(Map.of("accountingExportEnabled", false));
        assertFalse(report().contains(REPORT_TITLE));
    }

    /** Fichiers d'export déjà dans le dossier : un par jour, du premier au dernier compris. */
    private void plantDays(LocalDate first, LocalDate last) {
        for (LocalDate day = first; !day.isAfter(last); day = day.plusDays(1)) {
            archive.plant("comptabilite-complete-" + day + ".xlsx");
        }
    }

    private static String file(int year, int month, int day) {
        return "comptabilite-complete-" + LocalDate.of(year, month, day) + ".xlsx";
    }

    @Test
    void theFrequencyDecidesTheDaysTheNumberKeptAndTheWarning() throws Exception {
        enable();
        long courant = accountId(overview(), "Compte courant");
        openExercise(day(30));
        add(entry("INCOME", day(20), courant, "500.00", "Subvention"));

        // Les valeurs du réglage sont celles que le service connaît ; toute autre vaut « chaque semaine »
        assertEquals(Set.of(ExportFrequency.values()),
                SettingsService.ACCOUNTING_EXPORT_FREQUENCIES.stream().map(ExportFrequency::of).collect(Collectors.toSet()));
        SettingsService.ACCOUNTING_EXPORT_FREQUENCIES.forEach(name -> assertEquals(name, ExportFrequency.of(name).name()));
        assertEquals(ExportFrequency.WEEKLY, ExportFrequency.of(null));
        assertEquals(ExportFrequency.WEEKLY, ExportFrequency.of("n'importe quoi"));

        // Chaque semaine, sans choix : dépôt le samedi 5 décembre, douze gardés
        exports.runScheduled();
        assertEquals(List.of(file(2026, 12, 5)), archive.names());
        mvc.perform(get(EXPORT).with(admin())).andExpect(jsonPath("$.frequency").value("WEEKLY")).andExpect(jsonPath("$.keep").value(12));

        // « Chaque jour », choisi le lundi 7 : trente gardés ; les fichiers déjà là (treize) ne bougent pas au
        // changement de réglage ; dépôt dès la nuit suivante, un par jour, un seul pour deux passages le même jour
        // (autre serveur, redémarrage)
        plantTwelveSaturdays();
        clock.now = LocalDateTime.of(2026, 12, 7, 10, 0);
        settings(Map.of("accountingExportFrequency", "DAILY"));
        mvc.perform(get(EXPORT).with(admin())).andExpect(jsonPath("$.frequency").value("DAILY")).andExpect(jsonPath("$.keep").value(30));
        assertEquals(13, archive.names().size());
        clock.now = LocalDateTime.of(2026, 12, 8, 1, 0);
        exports.runScheduled();
        exports.runScheduled();
        assertEquals(2, archive.attempts());
        clock.now = LocalDateTime.of(2026, 12, 9, 1, 0);
        exports.runScheduled();
        assertEquals(3, archive.attempts());
        assertTrue(archive.names().containsAll(List.of(file(2026, 12, 8), file(2026, 12, 9))), archive.names().toString());
        assertEquals(15, archive.names().size(), "trente gardés : rien à retirer");

        // Trente fichiers datés, du 10 novembre au 9 décembre : celui du 10 décembre fait partir le plus ancien
        archive.clear();
        plantDays(LocalDate.of(2026, 11, 10), LocalDate.of(2026, 12, 9));
        clock.now = LocalDateTime.of(2026, 12, 10, 1, 0);
        exports.runScheduled();
        List<String> kept = archive.names();
        assertEquals(30, kept.size(), kept.toString());
        assertFalse(kept.contains(file(2026, 11, 10)), kept.toString());
        assertTrue(kept.containsAll(List.of(file(2026, 11, 11), file(2026, 12, 10))), kept.toString());

        // Retour à « chaque semaine » : rien n'est retiré au changement ; rien le vendredi ; le dépôt du samedi 12
        // ramène le dossier aux douze plus récents
        settings(Map.of("accountingExportFrequency", "WEEKLY"));
        assertEquals(30, archive.names().size());
        int attempts = archive.attempts();
        clock.now = LocalDateTime.of(2026, 12, 11, 1, 0);
        exports.runScheduled();
        assertEquals(attempts, archive.attempts());
        clock.now = LocalDateTime.of(2026, 12, 12, 1, 0);
        exports.runScheduled();
        kept = archive.names();
        assertEquals(12, kept.size(), kept.toString());
        assertTrue(kept.containsAll(List.of(file(2026, 12, 12), file(2026, 12, 10), file(2026, 11, 30))), kept.toString());
        assertFalse(kept.contains(file(2026, 11, 29)), kept.toString());

        // « Chaque mois » : douze gardés ; rien le 31 ni le 2 — un samedi —, dépôt le 1er
        settings(Map.of("accountingExportFrequency", "MONTHLY"));
        mvc.perform(get(EXPORT).with(admin())).andExpect(jsonPath("$.frequency").value("MONTHLY")).andExpect(jsonPath("$.keep").value(12));
        attempts = archive.attempts();
        clock.now = LocalDateTime.of(2026, 12, 31, 1, 0);
        exports.runScheduled();
        assertEquals(attempts, archive.attempts());
        clock.now = LocalDateTime.of(2027, 1, 1, 1, 0);
        exports.runScheduled();
        assertEquals(attempts + 1, archive.attempts());
        assertTrue(archive.names().contains(file(2027, 1, 1)), archive.names().toString());
        clock.now = LocalDateTime.of(2027, 1, 2, 1, 0);
        exports.runScheduled();
        assertEquals(attempts + 1, archive.attempts());

        // Serveur à l'heure universelle, le 31 janvier à 23 h 30 : à Paris, c'est le 1er février — jour dû, classeur du 1er
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("horloge", Clock.fixed(Instant.parse("2027-01-31T23:30:00Z"), ZoneOffset.UTC));
        new WeeklyExportService(accounting, workbooks, archive, settings, new AppEnvironment("prod"),
                beans.getBeanProvider(Clock.class), 12).runScheduled();
        assertTrue(archive.names().contains(file(2027, 2, 1)), archive.names().toString());

        // Valeur illisible en base (écrite à la main, autre version) : comme « chaque semaine », sans exception
        jdbc.update("UPDATE app_settings SET setting_value = ? WHERE setting_key = ?", "n'importe quoi", FREQUENCY);
        attempts = archive.attempts();
        clock.now = LocalDateTime.of(2027, 2, 5, 1, 0);
        assertDoesNotThrow(() -> exports.runScheduled());
        assertEquals(attempts, archive.attempts());
        clock.now = LocalDateTime.of(2027, 2, 6, 1, 0);
        assertDoesNotThrow(() -> exports.runScheduled());
        assertTrue(archive.names().contains(file(2027, 2, 6)), archive.names().toString());
        mvc.perform(get(EXPORT).with(admin())).andExpect(jsonPath("$.frequency").value("WEEKLY"));

        // Rapport du lundi : le délai avant l'avertissement suit la fréquence. Dernière réussite : le 6 février
        settings(Map.of("accountingExportFrequency", "DAILY"));
        clock.now = LocalDateTime.of(2027, 2, 8, 7, 30);
        assertFalse(report().contains(REPORT_TITLE), "deux jours sans dépôt : pas encore signalé");
        clock.now = LocalDateTime.of(2027, 2, 10, 7, 30);
        String daily = report();
        assertTrue(daily.contains("Aucun export n'a réussi depuis le 06/02/2027 (plus de 3 jours)."), daily);
        settings(Map.of("accountingExportFrequency", "WEEKLY"));
        assertFalse(report().contains(REPORT_TITLE), "quatre jours sans dépôt en hebdomadaire : normal");
        clock.now = LocalDateTime.of(2027, 2, 15, 7, 30);
        assertTrue(report().contains("Aucun export n'a réussi depuis le 06/02/2027 (plus de 8 jours)."));
        settings(Map.of("accountingExportFrequency", "MONTHLY"));
        clock.now = LocalDateTime.of(2027, 2, 26, 7, 30);
        assertFalse(report().contains(REPORT_TITLE), "vingt jours sans dépôt en mensuel : normal");
        clock.now = LocalDateTime.of(2027, 3, 11, 7, 30);
        String monthly = report();
        assertTrue(monthly.contains("Aucun export n'a réussi depuis le 06/02/2027 (plus de 32 jours)."), monthly);
    }

    @Test
    void routesAreForAdministratorsOnlyNothingRunsWithoutAccountingAndTheStateStaysOutOfTheBackup() throws Exception {
        // Droits : membre, bureau, sans connexion, sans jeton CSRF, « Vue : Bureau »
        mvc.perform(get(EXPORT).with(membre())).andExpect(status().isForbidden());
        mvc.perform(get(EXPORT).with(bureau())).andExpect(status().isForbidden());
        mvc.perform(get(EXPORT)).andExpect(status().isUnauthorized());
        mvc.perform(post(EXPORT).with(membre()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(EXPORT).with(bureau()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post(EXPORT).with(csrf())).andExpect(status().isUnauthorized());
        mvc.perform(post(EXPORT).with(admin())).andExpect(status().isForbidden());
        send(put("/api/settings"), bureau(), Map.of("accountingExportEnabled", false)).andExpect(status().isForbidden());
        send(put("/api/settings"), bureau(), Map.of("accountingExportFrequency", "DAILY")).andExpect(status().isForbidden());
        assertEquals("WEEKLY", settings.accountingExportFrequency(), "le bureau ne règle pas la fréquence");
        MockHttpSession session = new MockHttpSession();
        var adminLogin = oidcLogin()
                .idToken(t -> t.claim("preferred_username", "admin@association.example").claim("name", "Admin Asso"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                        new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        mvc.perform(get("/api/me").session(session).with(adminLogin)).andExpect(status().isOk());
        mvc.perform(post("/api/me/view-as").session(session).with(adminLogin).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"profile\":\"BUREAU\"}")).andExpect(status().isOk());
        mvc.perform(get(EXPORT).session(session)).andExpect(status().isForbidden());
        mvc.perform(post(EXPORT).session(session).with(csrf())).andExpect(status().isForbidden());

        // Comptabilité vide (ni compte, ni comptabilité à part) : ni fichier, ni erreur, ni passage pris ; le bouton le dit
        mvc.perform(get(EXPORT).with(admin())).andExpect(status().isOk()).andExpect(jsonPath("$.configured").value(true));
        exports.runScheduled();
        String nothing = message(exportNow().andExpect(status().isBadRequest()));
        assertEquals("La comptabilité est vide : il n'y a rien à exporter", nothing);
        assertEquals(0, archive.attempts());
        assertFalse(report().contains(REPORT_TITLE), "comptabilité vide : aucun export n'est attendu");
        SettingsService.ACCOUNTING_EXPORT_STATE_KEYS.forEach(key -> assertNull(setting(key), key));

        // Préparée par un administrateur, encore fermée au bureau : elle est exportée — l'export est celui des
        // administrateurs, il ne dépend pas de l'ouverture au bureau
        ok(send(post(URL + "/defaults"), admin(), null));
        mvc.perform(get(URL).with(bureau())).andExpect(status().isForbidden());
        exports.runScheduled();
        assertEquals(List.of(SATURDAY), archive.names());
        mvc.perform(post(EXPORT).with(bureau()).with(csrf())).andExpect(status().isForbidden());

        // Réglage : activé au départ ; désactivé, plus de passage planifié — le bouton reste utilisable
        mvc.perform(get("/api/settings").with(membre())).andExpect(jsonPath("$.accountingExportEnabled").value(true));
        send(put("/api/settings"), admin(), Map.of("accountingExportEnabled", false))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accountingExportEnabled").value(false));
        clock.now = LocalDateTime.of(2026, 12, 12, 1, 0);
        exports.runScheduled();
        assertEquals(1, archive.attempts());
        assertEquals("2026-12-05", setting(SettingsService.ACCOUNTING_EXPORT_RUN_DAY), "passage du 12 non pris");
        exportNow().andExpect(status().isOk()).andExpect(jsonPath("$.lastFile").value("comptabilite-complete-2026-12-12.xlsx"));
        assertEquals(2, archive.attempts());

        // Fréquence : chaque semaine au départ, sans rien d'écrit ; réglée par un administrateur ; une valeur inconnue
        // est refusée ; une valeur illisible en base (écrite à la main, autre version) vaut « chaque semaine »
        mvc.perform(get("/api/settings").with(membre())).andExpect(jsonPath("$.accountingExportFrequency").value("WEEKLY"));
        assertNull(setting(FREQUENCY), "rien n'est écrit tant qu'aucun choix n'est fait");
        send(put("/api/settings"), admin(), Map.of("accountingExportFrequency", "DAILY"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accountingExportFrequency").value("DAILY"));
        String unknown = message(send(put("/api/settings"), admin(), Map.of("accountingExportFrequency", "HOURLY"))
                .andExpect(status().isBadRequest()));
        assertEquals("Fréquence de l'export de la comptabilité inconnue : HOURLY", unknown);
        assertEquals("DAILY", settings.accountingExportFrequency(), "refus sans effet");
        jdbc.update("UPDATE app_settings SET setting_value = ? WHERE setting_key = ?", "n'importe quoi", FREQUENCY);
        assertEquals("WEEKLY", settings.accountingExportFrequency());
        mvc.perform(get("/api/settings").with(admin())).andExpect(jsonPath("$.accountingExportFrequency").value("WEEKLY"));

        // Sans SharePoint sur ce serveur : rien de planifié, et le bouton dit pourquoi
        settings(Map.of("accountingExportEnabled", true));
        archive.setEnabled(false);
        mvc.perform(get(EXPORT).with(admin())).andExpect(status().isOk()).andExpect(jsonPath("$.configured").value(false));
        clock.now = LocalDateTime.of(2026, 12, 19, 1, 0);
        exports.runScheduled();
        String absent = message(exportNow().andExpect(status().isBadRequest()));
        assertTrue(absent.startsWith("SharePoint n'est pas configuré sur ce serveur"), absent);
        assertEquals(2, archive.attempts());
        assertNull(setting(SettingsService.ACCOUNTING_EXPORT_LAST_ERROR), "un refus n'est pas une erreur de l'export");
        archive.setEnabled(true);

        // L'état n'est pas dans la sauvegarde ; les réglages (activé ou non, fréquence), eux, y sont
        settings(Map.of("accountingExportFrequency", "MONTHLY"));
        archive.failNext(Step.PUT, new ExportArchiveException("SharePoint est injoignable pour le moment, réessayez plus tard"));
        exportNow().andExpect(status().isBadGateway());
        ObjectNode exported = backup();
        ArrayNode rows = (ArrayNode) exported.get("tables").get("app_settings");
        List<String> keys = new ArrayList<>();
        rows.forEach(row -> keys.add(row.get("setting_key").asText()));
        assertTrue(keys.contains("accounting_export_sharepoint_enabled"), keys.toString());
        assertTrue(keys.contains(FREQUENCY), keys.toString());
        assertTrue(keys.stream().noneMatch(SettingsService.ACCOUNTING_EXPORT_STATE_KEYS::contains), keys.toString());

        // Import d'un fichier qui porte un autre état (modifié à la main) : l'état reste celui de ce serveur ; le
        // réglage est restauré comme les autres
        for (String key : SettingsService.ACCOUNTING_EXPORT_STATE_KEYS) {
            rows.addObject().put("setting_key", key).put("setting_value", "2001-01-01T00:00:00");
        }
        settings(Map.of("accountingExportEnabled", false, "accountingExportFrequency", "DAILY"));
        Map<String, String> before = new LinkedHashMap<>();
        SettingsService.ACCOUNTING_EXPORT_STATE_KEYS.forEach(key -> before.put(key, setting(key)));
        assertEquals("2026-12-12T01:00", before.get(SettingsService.ACCOUNTING_EXPORT_LAST_SUCCESS_AT));
        assertNotNull(before.get(SettingsService.ACCOUNTING_EXPORT_LAST_ERROR));
        restore(exported);
        SettingsService.ACCOUNTING_EXPORT_STATE_KEYS.forEach(key -> assertEquals(before.get(key), setting(key), key));
        assertTrue(settings.accountingExportEnabled(), "réglage restauré depuis le fichier");
        assertEquals("MONTHLY", settings.accountingExportFrequency(), "fréquence restaurée depuis le fichier");

        // Fichier d'avant ce réglage (sans la clé) : chaque semaine, comme avant
        for (int i = rows.size() - 1; i >= 0; i--) {
            if (FREQUENCY.equals(rows.get(i).get("setting_key").asText())) {
                rows.remove(i);
            }
        }
        restore(exported);
        assertEquals("WEEKLY", settings.accountingExportFrequency());
        SettingsService.ACCOUNTING_EXPORT_STATE_KEYS.forEach(key -> assertEquals(before.get(key), setting(key), key));
    }

    /**
     * Planification activée, comme en production (le profil de test la coupe : les autres tests appellent le passage
     * eux-mêmes) : le passage de chaque nuit est bien inscrit auprès du planificateur de Spring, une seule fois.
     */
    @Nested
    @TestPropertySource(properties = "asso.backup.scheduler-enabled=true")
    class Planification {

        @Autowired private ScheduledTaskHolder scheduler;

        @Test
        void theNightlyPassageIsRegisteredWithTheScheduler() {
            List<CronTask> weekly = scheduler.getScheduledTasks().stream()
                    .filter(task -> task.toString().contains("WeeklyExportScheduler.exportToSharePoint"))
                    .map(task -> (CronTask) task.getTask()).toList();
            assertEquals(1, weekly.size(), scheduler.getScheduledTasks().toString());
            assertEquals("0 0 1 * * *", weekly.get(0).getExpression());
        }
    }
}
