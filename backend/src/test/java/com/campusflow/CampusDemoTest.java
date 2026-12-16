package com.campusflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

@SpringBootTest(properties={"spring.datasource.url="+CampusDemo.URL,"spring.datasource.username=sa",
    "spring.datasource.password=","campusflow.checkin.mqtt.enabled=false","campusflow.checkin.device-bindings=",
    "CF_ADMIN_USERNAME=","CF_ADMIN_PASSWORD=","spring.flyway.locations=classpath:db/real-migration"})
@AutoConfigureMockMvc
class CampusDemoTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    private MockHttpSession login(String name) throws Exception {
        return (MockHttpSession)mvc.perform(post("/api/auth/login").with(csrf()).param("username",name)
            .param("password","local-test-only")).andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }

    private ObjectNode readRoom(MockHttpSession session) throws Exception {
        var response = mvc.perform(get("/api/data/spaces").session(session)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsByteArray();
        var room = (ObjectNode)json.readTree(response).get(0);
        room.putArray("openDays").add(1).add(2).add(3).add(4).add(5).add(6).add(7);
        room.putArray("facilities").add("SEAT");
        return room;
    }

    @Test void isolatedDemoSupportsSearchAndTwoConcurrentEditors() throws Exception {
        CampusDemo.seed(jdbc,encoder,"local-test-only");
        mvc.perform(get("/api/spaces").session(login("demo_user")).param("latitude","27.895403")
            .param("longitude","112.923703").param("openOnly","true")).andExpect(status().isOk())
            .andExpect(jsonPath("total").value(1));
        var web = login("demo_admin");
        var mobile = login("demo_admin");
        var first = readRoom(web);
        var stale = readRoom(mobile);
        String path = "/api/data/spaces/" + first.get("id").asLong();
        mvc.perform(put(path).session(web).with(csrf()).contentType("application/json")
            .content(first.put("capacity",80).toString())).andExpect(status().isOk()).andExpect(jsonPath("version").value(3));
        mvc.perform(put(path).session(mobile).with(csrf()).contentType("application/json")
            .content(stale.put("capacity",90).toString())).andExpect(status().isConflict())
            .andExpect(jsonPath("code").value("SPACE_VERSION_CONFLICT"));
        var latest = readRoom(mobile);
        mvc.perform(put(path).session(mobile).with(csrf()).contentType("application/json")
            .content(latest.put("enabled",false).toString())).andExpect(status().isOk())
            .andExpect(jsonPath("capacity").value(80)).andExpect(jsonPath("version").value(4));
    }
}
