package com.repoinsight.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;

class CorsConfigTest {

    @SuppressWarnings("unchecked")
    private static CorsConfiguration configFor(String... origins) throws Exception {
        CorsRegistry registry = new CorsRegistry();
        new CorsConfig(origins).addCorsMappings(registry);
        Method m = CorsRegistry.class.getDeclaredMethod("getCorsConfigurations");
        m.setAccessible(true);
        return ((Map<String, CorsConfiguration>) m.invoke(registry)).get("/api/**");
    }

    @Test
    void onlyTheConfiguredOriginsAreAllowedWithCredentials() throws Exception {
        CorsConfiguration cors = configFor("http://localhost:5173", "https://app.example.com");

        assertEquals(List.of("http://localhost:5173", "https://app.example.com"), cors.getAllowedOrigins());
        assertTrue(cors.getAllowCredentials());
        assertEquals("http://localhost:5173", cors.checkOrigin("http://localhost:5173"));
        assertEquals(null, cors.checkOrigin("https://evil.example.com"));
        assertEquals(null, cors.checkOrigin("http://localhost:5173.evil.com"));
        assertEquals(List.of("GET", "POST", "OPTIONS"), cors.getAllowedMethods());
        assertFalse(cors.getAllowedHeaders().contains("*"));
    }

    @Test
    void aWildcardOriginIsRefusedBecauseCredentialsAreAllowed() {
        assertThrows(IllegalArgumentException.class, () -> new CorsConfig(new String[] {"*"}));
        assertThrows(IllegalArgumentException.class, () -> new CorsConfig(new String[] {"https://*.example.com"}));
    }
}
