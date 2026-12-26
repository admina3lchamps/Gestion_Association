package asso.gestion.signin;

import asso.gestion.security.Roles;
import asso.gestion.signin.SignInTestConfig.Mails;
import asso.gestion.signin.SignInTestConfig.TestClock;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static asso.gestion.signin.SignInTestConfig.settled;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "asso.mail.app-url=https://association.example/")
@ActiveProfiles("test")
@Import(SignInTestConfig.class)
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class SignInAdministrationTests {

    private static final String URL = "/api/admin/sign-in-failures";
    private static final String ACCOUNT = "invite@association.example";
    private static final String IP = "10.2.3.4";
    private static final String ONE = "{\"ids\":[1]}";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SignInFailureLog failures;
    @Autowired private TestClock clock;
    @Autowired private Mails mails;
    @Autowired(required = false) private List<ScheduledTaskHolder> planned = List.of();

    private static RequestPostProcessor admin() {
        return user("admin").authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
    }

    private void fail(String ip, String username, int times) {
        var request = new MockHttpServletRequest();
        request.setRemoteAddr(ip);
        for (int i = 0; i < times; i++) failures.record(request, SignInReason.NO_ACCESS, "", username);
        settled(failures);
    }

    private ResultActions write(String action, String body) throws Exception {
        return mvc.perform(post(URL + action).with(admin()).with(csrf()).contentType(APPLICATION_JSON).content(body));
    }

    private ResultActions settings(String body) throws Exception {
        return mvc.perform(put("/api/settings").with(admin()).with(csrf()).contentType(APPLICATION_JSON).content(body));
    }

    private List<String> accounts() {
        return jdbc.queryForList("SELECT username FROM sign_in_failure ORDER BY id", String.class);
    }

    private List<String> history() {
        return jdbc.queryForList("SELECT label FROM change_log WHERE label LIKE '%de connexion effac%' ORDER BY id", String.class);
    }

    @Test
    void onlyAdministratorsOutsideViewAsCanReadDownloadOrDelete() throws Exception {
        fail(IP, ACCOUNT, 1);
        var view = new MockHttpSession();
        mvc.perform(get("/api/me").with(oidcLogin().idToken(t -> t.claim("preferred_username", "membre@association.example"))
                .authorities(new SimpleGrantedAuthority("ROLE_MEMBRE")))).andExpect(status().isOk());
        var login = oidcLogin().idToken(t -> t.claim("preferred_username", "admin@association.example"))
                .authorities(new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority("ROLE_MEMBRE"),
                        new SimpleGrantedAuthority("ROLE_BUREAU"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
        mvc.perform(post("/api/me/view-as").session(view).with(login).with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"profile\":\"MEMBRE\",\"username\":\"membre@association.example\"}")).andExpect(status().isOk());
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
        mvc.perform(get(URL).session(view)).andExpect(status().isForbidden());
        for (var who : List.of(user("membre").roles("MEMBRE"), user("bureau").roles("MEMBRE", "BUREAU"),
                user("admin").authorities(new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority("ROLE_MEMBRE"),
                        new SimpleGrantedAuthority(Roles.VIEW_AS_PREFIX + "membre\nMembre")))) {
            mvc.perform(get(URL).with(who)).andExpect(status().isForbidden()).andExpect(forwardedUrl(null));
            for (String action : List.of("/delete", "/export")) {
                mvc.perform(post(URL + action).with(who).with(csrf()).contentType(APPLICATION_JSON).content(ONE))
                        .andExpect(status().isForbidden()).andExpect(forwardedUrl(null));
            }
        }
        for (String action : List.of("/delete", "/export")) {
            mvc.perform(post(URL + action).with(csrf()).contentType(APPLICATION_JSON).content(ONE))
                    .andExpect(status().isUnauthorized());
            mvc.perform(post(URL + action).session(view).with(csrf()).contentType(APPLICATION_JSON).content(ONE))
                    .andExpect(status().isForbidden());
            mvc.perform(post(URL + action).with(admin()).contentType(APPLICATION_JSON).content(ONE))
                    .andExpect(status().isForbidden());
        }
        mvc.perform(put("/api/settings").with(user("bureau").roles("MEMBRE", "BUREAU")).with(csrf())
                .contentType(APPLICATION_JSON).content("{\"signInAlertEnabled\":false}")).andExpect(status().isForbidden());
        assertThat(accounts()).containsExactly(ACCOUNT);
        assertThat(history()).isEmpty();
        assertThat(mails.sent).isEmpty();
    }

    @Test
    void theWorkbookFollowsTheSelectionAndTheBackupNeverContainsTheJournal() throws Exception {
        fail(IP, ACCOUNT, 2);
        fail("10.2.3.5", "=1+2", 1);
        fail("10.2.3.6", "autre@association.example", 1);
        jdbc.update("UPDATE sign_in_failure SET probable = TRUE, country = 'FR', host = 'machine.association.example' WHERE id = 2");
        // Motif d'une version plus récente, après un retour arrière
        jdbc.update("UPDATE sign_in_failure SET reason = 'MOTIF_A_VENIR' WHERE id = 3");
        mvc.perform(get(URL).with(admin())).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].id").value(3)).andExpect(jsonPath("$[0].reason").value("OTHER"))
                .andExpect(jsonPath("$[1].probable").value(true))
                .andExpect(jsonPath("$[1].host").value("machine.association.example"))
                .andExpect(jsonPath("$[1].country").value("FR")).andExpect(jsonPath("$[2].ip").value(IP))
                .andExpect(jsonPath("$[2].username").value(ACCOUNT)).andExpect(jsonPath("$[2].reason").value("NO_ACCESS"))
                .andExpect(jsonPath("$[2].attempts").value(2)).andExpect(jsonPath("$[2].firstAt").exists())
                .andExpect(jsonPath("$[2].lastAt").exists()).andExpect(jsonPath("$[2].recentSeconds").doesNotExist());
        byte[] file = write("/export", "{\"ids\":[1,2]}").andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", containsString(".xlsx")))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andReturn().getResponse().getContentAsByteArray();
        try (var workbook = new XSSFWorkbook(new ByteArrayInputStream(file))) {
            var sheet = workbook.getSheetAt(0);
            assertThat(sheet.getLastRowNum()).isEqualTo(2);
            assertThat(DateUtil.isCellDateFormatted(sheet.getRow(1).getCell(0))).isTrue();
            assertThat(sheet.getRow(1).getCell(2).getNumericCellValue()).isEqualTo(2);
            var value = sheet.getRow(2).getCell(4);
            assertThat(value.getCellType()).isEqualTo(CellType.STRING);
            assertThat(value.getStringCellValue()).isEqualTo("=1+2");
            assertThat(sheet.getRow(2).getCell(5).getStringCellValue()).isEqualTo("Oui");
            assertThat(sheet.getRow(2).getCell(7).getStringCellValue()).contains("France");
        }
        var backup = mvc.perform(post("/api/backup/export").with(admin()).with(csrf())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(backup).doesNotContain("sign_in_failure", ACCOUNT, IP, "machine.association.example");
        assertThat(history()).isEmpty();
    }

    @Test
    void deletionCountsAttemptsAndLeavesOnlyANonReversibleMention() throws Exception {
        fail(IP, ACCOUNT, 2);
        for (int i = 1; i <= 3; i++) fail(IP, i + "@association.example", 1);
        for (String action : List.of("/delete", "/export")) {
            for (String invalid : List.of("{}", "{\"ids\":[]}", "{\"ids\":[1,1]}", "{\"ids\":[1,null]}", "{\"ids\":[1,99]}")) {
                write(action, invalid).andExpect(status().isBadRequest());
            }
        }
        assertThat(accounts()).hasSize(4);
        assertThat(history()).isEmpty();
        write("/delete", ONE).andExpect(status().isOk()).andExpect(jsonPath("$.deleted").value(2));
        write("/delete", "{\"ids\":[2,4]}").andExpect(status().isOk()).andExpect(jsonPath("$.deleted").value(2));
        assertThat(accounts()).containsExactly("2@association.example");
        write("/delete", "{\"ids\":[3]}").andExpect(status().isOk()).andExpect(jsonPath("$.deleted").value(1));
        assertThat(accounts()).isEmpty();
        assertThat(history()).containsExactly("2 tentatives de connexion effacées", "2 tentatives de connexion effacées",
                "1 tentative de connexion effacée");
        assertThat(jdbc.queryForList("SELECT * FROM change_log_row WHERE table_name = 'sign_in_failure'")).isEmpty();
    }

    @Test
    void retentionIsInMonthsAndIsAppliedOnNewFailures() throws Exception {
        settings("{\"signInRetentionMonths\":4,\"signInAlertEnabled\":false}").andExpect(status().isBadRequest());
        mvc.perform(get("/api/settings").with(admin())).andExpect(jsonPath("$.signInRetentionMonths").value(6))
                .andExpect(jsonPath("$.signInAlertEnabled").value(true));
        for (int months : List.of(12, 6, 3, 1)) {
            settings("{\"signInRetentionMonths\":" + months + ",\"signInAlertEnabled\":false}").andExpect(status().isOk())
                    .andExpect(jsonPath("$.signInRetentionMonths").value(months))
                    .andExpect(jsonPath("$.signInAlertEnabled").value(false));
        }
        fail(IP, ACCOUNT, 1);
        clock.advance(Duration.ofDays(20));
        fail(IP, "recent@association.example", 1);
        clock.advance(Duration.ofDays(12));
        fail(IP, "nouveau@association.example", 1);
        assertThat(accounts()).containsExactly("recent@association.example", "nouveau@association.example");
        clock.advance(Duration.ofDays(32));
        failures.purge();
        assertThat(accounts()).isEmpty();
        // Chaque nuit même quand la sauvegarde et les e-mails ne sont pas planifiés, comme ici
        assertThat(planned.stream().flatMap(p -> p.getScheduledTasks().stream()).map(Object::toString))
                .anyMatch(task -> task.contains("SignInFailureLog.purge"));
    }

    @Test
    void alertsAreAsynchronousAnonymousAndLimitedPerAddressOrAccount() throws Exception {
        fail(IP, ACCOUNT, 9);
        noMail();
        fail(IP, ACCOUNT, 1);
        oneMail();
        fail(IP, ACCOUNT, 1);
        noMail();
        // Seule l'adresse est commune, puis seul le compte : des sujets distincts.
        for (int i = 1; i <= 10; i++) fail("10.2.4.1", i + "@association.example", 1);
        oneMail();
        for (int i = 1; i <= 10; i++) fail("10.2.5." + i, "autre@association.example", 1);
        oneMail();
        clock.advance(Duration.ofHours(1));
        fail(IP, ACCOUNT, 10);
        oneMail();
        settings("{\"signInAlertEnabled\":false}").andExpect(status().isOk());
        fail("10.2.8.9", null, 12);
        noMail();
    }

    @Test
    void aFloodFromManyAddressesOnlySendsAFewAlerts() throws Exception {
        for (int i = 1; i <= 8; i++) fail("10.2.6." + i, null, 10);
        for (int i = 1; i <= 5; i++) oneMail();
        noMail();
        clock.advance(Duration.ofHours(1));
        fail("10.2.6.8", null, 10);
        oneMail();
    }

    @Test
    void aGroupedRowStraddlingTheHourOnlyContributesTheRecentAttempts() throws Exception {
        fail(IP, null, 8);
        clock.advance(Duration.ofMinutes(9));
        fail(IP, null, 1);
        clock.advance(Duration.ofMinutes(51));
        fail(IP, null, 8);
        noMail();
        fail(IP, null, 1);
        oneMail();
    }

    private void noMail() throws InterruptedException {
        assertThat(mails.sent.poll(200, TimeUnit.MILLISECONDS)).isNull();
    }

    private void oneMail() throws InterruptedException {
        var mail = mails.sent.poll(3, TimeUnit.SECONDS);
        assertThat(mail).isNotNull();
        assertThat(mail.thread()).isNotSameAs(Thread.currentThread());
        assertThat(mail.to()).isEqualTo("admin@association.example");
        assertThat(mail.subject()).contains("Alerte");
        assertThat(mail.html()).contains("https://association.example/?ouvrir=securite");
        assertThat(mail.subject() + mail.html()).doesNotContain("@association.example", "10.2.");
    }
}
