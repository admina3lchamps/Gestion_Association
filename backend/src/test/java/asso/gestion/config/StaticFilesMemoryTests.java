package asso.gestion.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.concurrent.ConcurrentMapCache;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping;
import org.springframework.web.servlet.resource.CachingResourceResolver;
import org.springframework.web.servlet.resource.ResourceHttpRequestHandler;

import java.net.URI;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Fichiers statiques ({@link SpaWebConfig}) : ce que le serveur garde en mémoire ne doit pas grossir avec les adresses
 * demandées. Une mémoire des emplacements ({@code CachingResourceResolver}, sans borne) retenait une entrée par
 * adresse : adresses sans fichier rendues par {@code index.html} (celles de l'application Angular), même fichier écrit
 * autrement ({@code %69cons/…}). Sous {@code /icons/…}, lu sans session, n'importe qui pouvait ainsi remplir la mémoire
 * du serveur, une adresse après l'autre.
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class StaticFilesMemoryTests {

    @Autowired private MockMvc mvc;
    @Autowired @Qualifier("resourceHandlerMapping") private HandlerMapping resources;

    @Test
    void theServerRemembersNothingOfTheAddressesItIsAsked() throws Exception {
        for (int i = 0; i < 3; i++) {
            mvc.perform(get("/icons/icon-192.png")).andExpect(status().isOk());
            mvc.perform(get("/manifest.webmanifest")).andExpect(status().isOk());
            mvc.perform(get("/index.html").with(user("membre").roles("MEMBRE"))).andExpect(status().isOk());
        }
        int files = remembered();
        assertTrue(files <= 3, "au plus un emplacement par fichier servi : " + files);

        // Sans session : adresses inventées sous /icons/ (accès libre), toutes différentes ; elles rendent index.html
        for (int i = 0; i < 200; i++) {
            mvc.perform(get("/icons/inconnu-" + i)).andExpect(status().isOk());
        }
        // Sans session : le même fichier, écrit de plusieurs façons
        for (String written : new String[]{"/%69cons/icon-192.png", "/i%63ons/icon-192.png", "/icons/%69con-192.png", "/icons/icon-192.pn%67"}) {
            mvc.perform(get(URI.create(written))).andExpect(status().isOk());
        }
        // Membre connecté : adresses de l'application Angular (rechargement d'une page), toutes différentes
        for (int i = 0; i < 200; i++) {
            mvc.perform(get("/planning/page-" + i).with(user("membre").roles("MEMBRE"))).andExpect(status().isOk());
        }
        // Membre connecté : noms à empreinte que cette version ne connaît pas (fichiers d'une autre version), tous différents
        for (int i = 0; i < 200; i++) {
            mvc.perform(get("/chunk-" + String.format("%08d", i) + ".js").with(user("membre").roles("MEMBRE"))).andExpect(status().isNotFound());
        }
        assertEquals(files, remembered(), "aucune de ces 604 adresses n'est retenue");

        // Les fichiers et les règles d'accès restent ceux d'avant
        mvc.perform(get("/icons/icon-192.png")).andExpect(status().isOk());
        mvc.perform(get("/icons/absent.png")).andExpect(status().isNotFound());
        mvc.perform(get("/planning/page-1")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/inconnu").with(user("membre").roles("MEMBRE"))).andExpect(status().isNotFound());
    }

    /** Nombre d'emplacements que les gestionnaires des fichiers statiques (fichiers à empreinte, et tout le reste) gardent en mémoire. */
    private int remembered() {
        var handlers = ((SimpleUrlHandlerMapping) resources).getUrlMap().values().stream()
                .filter(ResourceHttpRequestHandler.class::isInstance).map(ResourceHttpRequestHandler.class::cast).distinct().toList();
        assertTrue(handlers.size() >= 2, "le gestionnaire des fichiers à empreinte et celui du reste : " + handlers.size());
        return handlers.stream().flatMap(handler -> handler.getResourceResolvers().stream())
                .filter(CachingResourceResolver.class::isInstance)
                .mapToInt(r -> ((ConcurrentMapCache) ((CachingResourceResolver) r).getCache()).getNativeCache().size())
                .sum();
    }
}
