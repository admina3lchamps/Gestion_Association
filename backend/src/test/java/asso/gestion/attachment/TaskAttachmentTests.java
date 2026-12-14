package asso.gestion.attachment;

import asso.gestion.accounting.InMemoryReceiptStore;
import asso.gestion.accounting.ReceiptStore;
import asso.gestion.accounting.ReceiptStoreException;
import asso.gestion.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Pièces jointes d'une tâche (photo, PDF, document), sur un stockage en mémoire : types reconnus par le contenu,
 * limites, droits (tout membre qui voit la tâche ; saison terminée : voir {@code SeasonReadOnlyTests}), lecture en
 * téléchargement, Historique et annulation, suppression de la tâche, duplication d'un événement, sauvegarde.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(InMemoryReceiptStore.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class TaskAttachmentTests {

    private static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private InMemoryReceiptStore store;

    private static RequestPostProcessor membre() {
        return user("membre").roles("MEMBRE");
    }

    private static RequestPostProcessor autreMembre() {
        return user("claire").roles("MEMBRE");
    }

    private static RequestPostProcessor bureau() {
        return user("bureau").roles("MEMBRE", "BUREAU");
    }

    private static RequestPostProcessor admin() {
        return user("admin").authorities(new SimpleGrantedAuthority("ROLE_MEMBRE"), new SimpleGrantedAuthority("ROLE_BUREAU"),
                new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority(Roles.ADMIN_ACCOUNT_AUTHORITY));
    }

    /** Compte connecté sans aucun rôle (pas membre de l'association). */
    private static RequestPostProcessor invite() {
        return user("invite").roles();
    }

    private static String url(long taskId) {
        return "/api/tasks/" + taskId + "/attachments";
    }

    private ResultActions upload(long taskId, RequestPostProcessor who, String name, String type, byte[] bytes) throws Exception {
        return mvc.perform(multipart(url(taskId)).file(new MockMultipartFile("file", name, type, bytes)).with(who).with(csrf()));
    }

    private JsonNode ok(ResultActions result) throws Exception {
        return json.readTree(result.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode list(long taskId) throws Exception {
        return ok(mvc.perform(get(url(taskId)).with(membre())));
    }

    private long currentSeason() {
        return jdbc.queryForObject("SELECT id FROM seasons ORDER BY start_year DESC LIMIT 1", Long.class);
    }

    private int startYear() {
        return jdbc.queryForObject("SELECT start_year FROM seasons WHERE id = ?", Integer.class, currentSeason());
    }

    /** Tâches de la saison en cours, par identifiant. */
    private List<Long> tasks() {
        return jdbc.queryForList("SELECT t.id FROM planning_tasks t JOIN association_events e ON e.id = t.event_id "
                + "WHERE e.season_id = ? ORDER BY t.id", Long.class, currentSeason());
    }

    private int rows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM task_attachments", Integer.class);
    }

    /** Pièces jointes de tâches comptées à ce compte dans la limite du jour. */
    private int counted(String username) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM member_activity WHERE username = ? AND kind = ?",
                Integer.class, username, TaskAttachmentService.ACTIVITY);
    }

    /**
     * Envois simultanés d'un même membre, un par tâche donnée : chaque envoi qui arrive au dépôt y attend les autres
     * (une seconde au plus), comme des requêtes parallèles qui ont toutes passé les contrôles du début. Rend le statut
     * de chaque réponse ; {@code puts} compte les dépôts commencés.
     */
    private List<Integer> simultaneous(List<Long> taskIds, AtomicInteger puts) throws Exception {
        CountDownLatch arrived = new CountDownLatch(taskIds.size());
        store.beforePut(() -> {
            puts.incrementAndGet();
            arrived.countDown();
            try {
                arrived.await(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        ExecutorService pool = Executors.newFixedThreadPool(taskIds.size());
        try {
            List<Future<Integer>> sent = new ArrayList<>();
            for (long taskId : taskIds) {
                sent.add(pool.submit(() -> upload(taskId, membre(), "devis.pdf", "application/pdf", SampleFiles.pdf())
                        .andReturn().getResponse().getStatus()));
            }
            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> response : sent) {
                statuses.add(response.get(30, TimeUnit.SECONDS));
            }
            return statuses;
        } finally {
            pool.shutdownNow();
            store.beforePut(null);
        }
    }

    @Test
    void piecesJointesDUneTache() throws Exception {
        long task = tasks().get(0);
        long other = tasks().get(1);
        JsonNode empty = list(task);
        assertTrue(empty.get("enabled").asBoolean(), "stockage configuré");
        assertEquals(0, empty.get("attachments").size());

        // Tout membre ajoute : type lu dans le contenu (ni le nom ni le type annoncés), nom du fichier gardé et nettoyé
        JsonNode added = ok(upload(task, membre(), "Devis traiteur.DOC", "image/png", SampleFiles.docx()));
        JsonNode devis = added.get("attachments").get(0);
        assertEquals("Devis traiteur.docx", devis.get("name").asText());
        assertEquals(DOCX, devis.get("contentType").asText());
        assertEquals(SampleFiles.docx().length, devis.get("size").asLong());
        assertFalse(devis.get("createdBy").asText().isBlank());
        InMemoryReceiptStore.Entry stored = store.items().get(0);
        assertEquals(ReceiptStore.Area.TASKS, stored.area(), "rangé avec les fichiers des tâches, pas avec les justificatifs");
        assertEquals(List.of("Saison " + startYear() + "-" + (startYear() + 1)), stored.folders());
        assertEquals("t" + task + "_Devis traiteur.docx", stored.name());
        assertEquals(DOCX, stored.contentType());

        // Photo, PDF, classeur, présentation : cinq au plus par tâche
        ok(upload(task, autreMembre(), "IMG_0001.jpg", "image/jpeg", SampleFiles.jpeg()));
        ok(upload(task, bureau(), "../../secret/fac<ture>:1.exe", "application/x-msdownload", SampleFiles.pdf()));
        ok(upload(task, membre(), "Budget.xlsx", "", SampleFiles.xlsx()));
        JsonNode five = ok(upload(task, membre(), "", "application/octet-stream", SampleFiles.pptx()));
        List<String> names = new ArrayList<>();
        List<String> types = new ArrayList<>();
        five.get("attachments").forEach(a -> {
            names.add(a.get("name").asText());
            types.add(a.get("contentType").asText());
        });
        assertEquals(List.of("Devis traiteur.docx", "IMG_0001.jpg", "fac_ture_1.pdf", "Budget.xlsx", "Pièce jointe.pptx"), names);
        assertEquals(List.of(DOCX, "image/jpeg", "application/pdf", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                "application/vnd.openxmlformats-officedocument.presentationml.presentation"), types);
        upload(task, membre(), "photo.png", "image/png", SampleFiles.png()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("5")));
        assertEquals(5, rows());

        // Les autres types acceptés, sur une autre tâche
        for (byte[] accepted : List.of(SampleFiles.odt(), SampleFiles.ods(), SampleFiles.txt(), SampleFiles.png(), SampleFiles.webp())) {
            ok(upload(other, membre(), "fichier", "application/octet-stream", accepted));
        }
        List<String> otherTypes = new ArrayList<>();
        list(other).get("attachments").forEach(a -> otherTypes.add(a.get("contentType").asText()));
        assertEquals(List.of("application/vnd.oasis.opendocument.text", "application/vnd.oasis.opendocument.spreadsheet", "text/plain",
                "image/png", "image/webp"), otherTypes);

        // Refusés, et rien n'est déposé : HTML, SVG, programme, faux document Word, ancien .doc, vide, plus de 10 Mo
        long third = tasks().get(2);
        int files = store.items().size();
        for (byte[] bad : List.of(SampleFiles.html(), SampleFiles.svg(), SampleFiles.exe(), SampleFiles.fakeDocx(), SampleFiles.legacyDoc(),
                SampleFiles.docxWithMacros(), new byte[0])) {
            upload(third, membre(), "devis.docx", DOCX, bad).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.message").isNotEmpty());
        }
        upload(third, membre(), "page.html", "text/html", SampleFiles.html())
                .andExpect(jsonPath("$.message").value(containsString(".docx")));
        upload(third, membre(), "gros.jpg", "image/jpeg", SampleFiles.head(10 * 1024 * 1024 + 1, 0xFF, 0xD8, 0xFF, 0xE0))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value(containsString("10 Mo")));
        assertEquals(files, store.items().size());
        assertEquals(10, rows());

        // Lecture par tout membre : toujours en téléchargement, type pris dans la liste, rien gardé par le navigateur
        long devisId = devis.get("id").asLong();
        String read = url(task) + "/" + devisId + "/content";
        mvc.perform(get(read).with(autreMembre())).andExpect(status().isOk()).andExpect(content().bytes(SampleFiles.docx()))
                .andExpect(header().string("Content-Type", DOCX))
                .andExpect(header().string("Content-Disposition", containsString("attachment")))
                .andExpect(header().string("Content-Disposition", containsString("Devis")))
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));
        long textId = list(other).get("attachments").get(2).get("id").asLong();
        mvc.perform(get(url(other) + "/" + textId + "/content").with(membre())).andExpect(status().isOk())
                .andExpect(header().string("Content-Type", containsString("text/plain")))
                .andExpect(header().string("Content-Disposition", containsString("attachment")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"));

        // Droits : sans connexion, compte sans rôle ; pièce jointe d'une autre tâche, tâche inconnue : introuvables
        mvc.perform(get(read)).andExpect(status().isUnauthorized());
        mvc.perform(get(read).with(invite())).andExpect(status().isForbidden());
        mvc.perform(get(url(task)).with(invite())).andExpect(status().isForbidden());
        upload(third, invite(), "devis.pdf", "application/pdf", SampleFiles.pdf()).andExpect(status().isForbidden());
        mvc.perform(delete(url(task) + "/" + devisId).with(invite()).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(multipart(url(third)).file(new MockMultipartFile("file", "devis.pdf", "application/pdf", SampleFiles.pdf())).with(csrf()))
                .andExpect(status().isUnauthorized());
        mvc.perform(get(url(other) + "/" + devisId + "/content").with(membre())).andExpect(status().isNotFound());
        mvc.perform(delete(url(other) + "/" + devisId).with(membre()).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(get(url(task) + "/999999/content").with(membre())).andExpect(status().isNotFound());
        mvc.perform(get(url(999999)).with(membre())).andExpect(status().isNotFound());
        upload(999999, membre(), "devis.pdf", "application/pdf", SampleFiles.pdf()).andExpect(status().isNotFound());
        assertEquals(files, store.items().size());
        assertEquals(10, rows());

        // Tâche en cours d'édition par quelqu'un d'autre : ni ajout ni retrait
        mvc.perform(put("/api/locks/task/" + task).with(bureau()).with(csrf())).andExpect(status().isOk());
        mvc.perform(delete(url(task) + "/" + devisId).with(membre()).with(csrf())).andExpect(status().isConflict());
        upload(task, membre(), "x.pdf", "application/pdf", SampleFiles.pdf()).andExpect(status().isConflict());
        mvc.perform(delete("/api/locks/task/" + task).with(bureau()).with(csrf())).andExpect(status().isNoContent());

        // Retrait par un autre membre : la ligne disparaît, le fichier reste ; inscrit dans l'Historique
        JsonNode removed = ok(mvc.perform(delete(url(task) + "/" + devisId).with(autreMembre()).with(csrf())));
        assertEquals(4, removed.get("attachments").size());
        assertEquals(9, rows());
        assertEquals(files, store.items().size());
        mvc.perform(get(read).with(membre())).andExpect(status().isNotFound());
        List<String> labels = jdbc.queryForList("SELECT label FROM change_log ORDER BY id", String.class);
        assertTrue(labels.stream().anyMatch(l -> l.contains("Ajout de la pièce jointe « Devis traiteur.docx »")), labels.toString());
        assertTrue(labels.stream().anyMatch(l -> l.contains("Retrait de la pièce jointe « Devis traiteur.docx »")), labels.toString());

        // Son auteur annule le retrait : la pièce jointe revient, lisible
        JsonNode last = ok(mvc.perform(get("/api/my-changes/last").with(autreMembre())));
        assertTrue(last.get("label").asText().startsWith("Retrait de la pièce jointe"), last.toString());
        mvc.perform(post("/api/my-changes/" + last.get("id").asLong() + "/undo").with(autreMembre()).with(csrf())).andExpect(status().isOk());
        assertEquals(10, rows());
        mvc.perform(get(read).with(membre())).andExpect(status().isOk()).andExpect(content().bytes(SampleFiles.docx()));

        // Panne du stockage : jamais un 403 (les refus répétés alertent les administrateurs), rien n'est enregistré
        store.failNext(ReceiptStoreException.Reason.UNAVAILABLE);
        upload(third, membre(), "devis.pdf", "application/pdf", SampleFiles.pdf()).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").isNotEmpty());
        store.failNext(ReceiptStoreException.Reason.NOT_FOUND);
        mvc.perform(get(read).with(membre())).andExpect(status().isNotFound());
        assertEquals(10, rows());

        // Sans SharePoint : liste lisible, ajout refusé (409)
        store.setEnabled(false);
        assertFalse(list(task).get("enabled").asBoolean());
        assertEquals(5, list(task).get("attachments").size());
        upload(third, membre(), "devis.pdf", "application/pdf", SampleFiles.pdf()).andExpect(status().isConflict());
        store.setEnabled(true);
        assertEquals(10, rows());
    }

    @Test
    void tacheSupprimeeDupliqueeEtSauvegarde() throws Exception {
        long task = tasks().get(0);
        long eventId = jdbc.queryForObject("SELECT event_id FROM planning_tasks WHERE id = ?", Long.class, task);
        ok(upload(task, membre(), "Plan de salle.pdf", "application/pdf", SampleFiles.pdf()));
        ok(upload(task, membre(), "Liste.txt", "text/plain", SampleFiles.txt()));
        long attachment = list(task).get("attachments").get(0).get("id").asLong();

        // Dupliquer l'événement copie ses tâches, pas leurs pièces jointes
        mvc.perform(post("/api/events/" + eventId + "/duplicate").with(bureau()).with(csrf())).andExpect(status().isOk());
        assertEquals(2, rows());

        // Sauvegarde : l'index des pièces jointes y est, et revient à l'import
        String backup = mvc.perform(post("/api/backup/export").with(admin()).with(csrf())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertEquals(2, json.readTree(backup).get("tables").get("task_attachments").size());

        // Supprimer la tâche retire son index ; les fichiers restent dans le stockage
        mvc.perform(delete("/api/tasks/" + task).with(membre()).with(csrf())).andExpect(status().isNoContent());
        assertEquals(0, rows());
        assertEquals(2, store.items().size());
        mvc.perform(get(url(task) + "/" + attachment + "/content").with(membre())).andExpect(status().isNotFound());

        mvc.perform(post("/api/backup/import").with(admin()).with(csrf()).contentType(MediaType.APPLICATION_JSON).content(backup))
                .andExpect(status().isOk());
        assertEquals(2, rows());
        mvc.perform(get(url(task) + "/" + attachment + "/content").with(membre())).andExpect(status().isOk())
                .andExpect(content().bytes(SampleFiles.pdf()));
    }

    /** Nombre de pièces jointes de chaque tâche de la saison en cours, tel que le tableau de bord le donne. */
    private Map<Long, Integer> dashboardCounts() throws Exception {
        Map<Long, Integer> counts = new HashMap<>();
        ok(mvc.perform(get("/api/dashboard").with(membre()))).get("tasks")
                .forEach(t -> counts.put(t.get("id").asLong(), t.get("attachmentCount").asInt()));
        return counts;
    }

    @Test
    void compteurDesPiecesJointesDansLaListeDesTaches() throws Exception {
        long task = tasks().get(0);
        long other = tasks().get(1);
        assertTrue(dashboardCounts().values().stream().allMatch(n -> n == 0), "aucune pièce jointe au départ");

        ok(upload(task, membre(), "Plan de salle.pdf", "application/pdf", SampleFiles.pdf()));
        assertEquals(1, dashboardCounts().get(task));
        assertEquals(0, dashboardCounts().get(other));

        ok(upload(task, autreMembre(), "IMG_0001.jpg", "image/jpeg", SampleFiles.jpeg()));
        ok(upload(task, membre(), "Liste.txt", "text/plain", SampleFiles.txt()));
        ok(upload(other, membre(), "Devis.pdf", "application/pdf", SampleFiles.pdf()));
        Map<Long, Integer> counts = dashboardCounts();
        assertEquals(3, counts.get(task));
        assertEquals(1, counts.get(other));
        assertEquals(4, counts.values().stream().mapToInt(Integer::intValue).sum(), "chaque fichier compté une fois, sur sa tâche");

        // Tâche modifiée : sa réponse garde le compte
        JsonNode dashboardTask = null;
        for (JsonNode t : ok(mvc.perform(get("/api/dashboard").with(membre()))).get("tasks")) {
            if (t.get("id").asLong() == task) {
                dashboardTask = t;
            }
        }
        JsonNode updated = ok(mvc.perform(put("/api/tasks/" + task).with(membre()).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content(dashboardTask.toString())));
        assertEquals(3, updated.get("attachmentCount").asInt());

        // Après un retrait
        long first = list(task).get("attachments").get(0).get("id").asLong();
        ok(mvc.perform(delete(url(task) + "/" + first).with(membre()).with(csrf())));
        assertEquals(2, dashboardCounts().get(task));
        assertEquals(1, dashboardCounts().get(other));

        // Qui ne voit pas la tâche ne voit pas non plus le compte
        mvc.perform(get("/api/dashboard")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/dashboard").with(invite())).andExpect(status().isForbidden());
    }

    @Test
    void saisonTermineeEnConsultationSeule() throws Exception {
        long task = tasks().get(0);
        ok(upload(task, membre(), "devis.pdf", "application/pdf", SampleFiles.pdf()));
        long attachment = list(task).get("attachments").get(0).get("id").asLong();
        long addition = jdbc.queryForObject("SELECT MAX(id) FROM change_log", Long.class);

        // La saison de la tâche se termine : une saison plus récente existe
        long season = currentSeason();
        int year = startYear();
        jdbc.update("UPDATE seasons SET start_year = 2019 WHERE id = ?", season);
        jdbc.update("INSERT INTO seasons (start_year) VALUES (?)", year + 1);

        // Lecture toujours permise ; ni ajout, ni retrait, ni annulation par l'auteur (409), et rien ne change
        mvc.perform(get(url(task) + "/" + attachment + "/content").with(membre())).andExpect(status().isOk());
        upload(task, membre(), "devis.pdf", "application/pdf", SampleFiles.pdf()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(containsString("consultation seule")));
        mvc.perform(delete(url(task) + "/" + attachment).with(membre()).with(csrf())).andExpect(status().isConflict());
        mvc.perform(get("/api/my-changes/last").with(membre())).andExpect(status().isNoContent());
        mvc.perform(post("/api/my-changes/" + addition + "/undo").with(membre()).with(csrf())).andExpect(status().isConflict());
        assertEquals(1, rows());
        assertEquals(1, store.items().size());
    }

    @Test
    void unSimpleMembreEstBorneParJour() throws Exception {
        long task = tasks().get(0);
        jdbc.update("INSERT INTO member_activity (username, kind, amount, created_at) VALUES ('membre', ?, ?, CURRENT_TIMESTAMP)",
                TaskAttachmentService.ACTIVITY, TaskAttachmentService.MEMBER_FILES_PER_DAY);
        upload(task, membre(), "devis.pdf", "application/pdf", SampleFiles.pdf()).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(containsString("24 heures")));
        assertEquals(0, store.items().size());
        // Un autre membre, le bureau : non concernés
        ok(upload(task, autreMembre(), "devis.pdf", "application/pdf", SampleFiles.pdf()));
        ok(upload(task, bureau(), "devis.pdf", "application/pdf", SampleFiles.pdf()));
        assertEquals(1, jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM member_activity WHERE username = 'claire' AND kind = ?",
                Integer.class, TaskAttachmentService.ACTIVITY));
        assertEquals(0, jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM member_activity WHERE username = 'bureau' AND kind = ?",
                Integer.class, TaskAttachmentService.ACTIVITY));
    }

    @Test
    void envoisSimultanesSurUneTachePresquePleine() throws Exception {
        long task = tasks().get(0);
        for (int i = 0; i < 4; i++) {
            ok(upload(task, membre(), "devis.pdf", "application/pdf", SampleFiles.pdf()));
        }
        AtomicInteger puts = new AtomicInteger(4);
        List<Integer> statuses = simultaneous(List.of(task, task, task, task), puts);

        // Une seule place : un envoi passe, les autres sont refusés (400)
        assertEquals(List.of(200, 400, 400, 400), statuses.stream().sorted().toList());
        assertEquals(5, rows());
        // Aucun fichier sans ligne dans l'index, et tout fichier déposé est compté dans la limite du jour
        assertEquals(rows(), store.items().size(), "fichiers déposés sans ligne dans l'index");
        assertTrue(counted("membre") >= puts.get(), "dépôts " + puts.get() + ", comptés " + counted("membre"));
    }

    @Test
    void envoisSimultanesBornesParJour() throws Exception {
        List<Long> five = tasks().subList(0, 5);
        jdbc.update("INSERT INTO member_activity (username, kind, amount, created_at) VALUES ('membre', ?, ?, CURRENT_TIMESTAMP)",
                TaskAttachmentService.ACTIVITY, TaskAttachmentService.MEMBER_FILES_PER_DAY - 2);
        List<Integer> statuses = simultaneous(five, new AtomicInteger());

        // Deux fichiers restaient permis : deux envois passent, les autres sont refusés, sans rien laisser dans le stockage
        assertEquals(List.of(200, 200, 400, 400, 400), statuses.stream().sorted().toList());
        assertEquals(2, rows());
        assertEquals(rows(), store.items().size(), "fichiers déposés sans ligne dans l'index");
        assertEquals(TaskAttachmentService.MEMBER_FILES_PER_DAY, counted("membre"));
    }

    @Test
    void fichierRetireDuStockageQuandLIndexEchoue() throws Exception {
        long task = tasks().get(0);
        long season = currentSeason();
        int year = startYear();
        // Pendant l'envoi, la saison de la tâche se termine : l'index est refusé (409), le fichier déposé est retiré
        store.beforePut(() -> {
            jdbc.update("UPDATE seasons SET start_year = 2019 WHERE id = ?", season);
            jdbc.update("INSERT INTO seasons (start_year) VALUES (?)", year + 1);
        });
        upload(task, membre(), "devis.pdf", "application/pdf", SampleFiles.pdf()).andExpect(status().isConflict());
        store.beforePut(null);
        assertEquals(0, rows());
        assertEquals(List.of(), store.items(), "fichier déposé sans ligne dans l'index");
        // L'envoi est compté : un dépôt a eu lieu
        assertEquals(1, counted("membre"));
    }
}
