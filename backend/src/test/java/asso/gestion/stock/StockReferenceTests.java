package asso.gestion.stock;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.hasItem;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class StockReferenceTests {
    @Autowired private MockMvc mvc;

    @Test
    void managesLocationsAndUnitsWithoutLosingExistingItems() throws Exception {
        var member = user("membre").roles("MEMBRE");
        var bureau = user("bureau").roles("MEMBRE", "BUREAU");
        var stock = "/api/stocks";
        var locations = stock + "/locations";
        var units = stock + "/units";
        mvc.perform(post(stock).with(member).with(csrf()).contentType(APPLICATION_JSON)
                        .content("""
                                {"name":"Marmites","category":"Cuisine","location":"Réserve test","unit":"caisses"}"""))
                .andExpect(status().isOk());
        mvc.perform(get(locations).with(member)).andExpect(status().isOk()).andExpect(jsonPath("$", hasItem("Réserve test")));
        mvc.perform(get(units).with(member)).andExpect(status().isOk()).andExpect(jsonPath("$", hasItem("caisses")));
        mvc.perform(post(locations).with(member).with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"name\":\"Local\"}")).andExpect(status().isForbidden());
        mvc.perform(post(locations).with(bureau).with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"name\":\"Local\"}")).andExpect(status().isOk()).andExpect(jsonPath("$", hasItem("Local")));
        mvc.perform(post(locations).with(bureau).with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"name\":\"local\"}")).andExpect(status().isBadRequest());
        mvc.perform(put(locations + "/rename").with(bureau).with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"from\":\"Réserve test\",\"to\":\"Placard\"}")).andExpect(status().isOk());
        mvc.perform(put(units + "/rename").with(bureau).with(csrf()).contentType(APPLICATION_JSON)
                .content("{\"from\":\"caisses\",\"to\":\"lots\"}")).andExpect(status().isOk());
        mvc.perform(get(stock).with(member)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.name == 'Marmites')].location", hasItem("Placard")))
                .andExpect(jsonPath("$[?(@.name == 'Marmites')].unit", hasItem("lots")));
        mvc.perform(delete(units).param("name", "lots").with(bureau).with(csrf())).andExpect(status().isBadRequest());
        mvc.perform(delete(locations).param("name", "Local").with(bureau).with(csrf())).andExpect(status().isNoContent());
    }
}
