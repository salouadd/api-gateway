package com.neobank.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.neobank.gateway.security.SecurityConfig;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "gateway.rate-limit.enabled=false"
})
class ProxyRoutingIntegrationTests {

    private static final String ISSUER = "identity-service";
    private static final String AUDIENCE = "financial-coach-service";
    private static final String USER_ID = "0b2f6a4e-1c1d-4f3e-9d57-8a3c1f2e9b10";
    private static final KeyPair KEYS = generateKeys();
    private static final Upstream UPSTREAM = new Upstream();

    @LocalServerPort
    private int port;

    private WebTestClient webTestClient;

    @DynamicPropertySource
    static void routesToLocalStub(DynamicPropertyRegistry registry) {
        registry.add("gateway.services.identity", UPSTREAM::url);
        registry.add("gateway.services.financial-coach", UPSTREAM::url);
    }

    @BeforeEach
    void resetStub() {
        UPSTREAM.status.set(200);
        UPSTREAM.responseBody.set("{\"ok\":true}");
        UPSTREAM.request.set(null);
        webTestClient = WebTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
    }

    @AfterAll
    static void stopStub() {
        UPSTREAM.close();
    }

    @Test
    void routeCoachPreserveLeCheminEtLeBearerToken() throws Exception {
        String jwt = token("ROLE_USER");

        webTestClient.get().uri("/api/v1/coach/recommendations?period=month")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
                .exchange()
                .expectStatus().isOk();

        RecordedRequest request = UPSTREAM.request.get();
        assertThat(request.path()).isEqualTo("/api/v1/coach/recommendations?period=month");
        assertThat(request.authorization()).isEqualTo("Bearer " + jwt);
    }

    @Test
    void routeIdentityDirecteTransmetLesClaimsSansConfondreSubEtUserId() throws Exception {
        String jwt = token("USER");

        webTestClient.get().uri("/users/me")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
                .exchange()
                .expectStatus().isOk();

        RecordedRequest request = UPSTREAM.request.get();
        assertThat(request.path()).isEqualTo("/users/me");
        assertThat(request.authorization()).isEqualTo("Bearer " + jwt);
        assertThat(request.userId()).isEqualTo(USER_ID);
        assertThat(request.userRole()).isEqualTo("ROLE_USER");
    }

    @Test
    void registerEtLoginSontPublicsEtPreserventMethodeCheminCorpsEtReponse() {
        String registration = "{\"email\":\"user@example.invalid\",\"password\":\"test-password\","
                + "\"firstName\":\"Test\",\"lastName\":\"User\"}";
        UPSTREAM.status.set(201);
        UPSTREAM.responseBody.set("{\"id\":\"created\"}");

        webTestClient.post().uri("/users/register")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(registration)
                .exchange()
                .expectStatus().isCreated()
                .expectBody().json("{\"id\":\"created\"}");

        RecordedRequest registerRequest = UPSTREAM.request.get();
        assertThat(registerRequest.method()).isEqualTo("POST");
        assertThat(registerRequest.path()).isEqualTo("/users/register");
        assertThat(registerRequest.body()).isEqualTo(registration);
        assertThat(registerRequest.authorization()).isNull();

        String login = "{\"email\":\"user@example.invalid\",\"password\":\"test-password\"}";
        UPSTREAM.status.set(200);
        UPSTREAM.responseBody.set("{\"accessToken\":\"test-token\",\"tokenType\":\"Bearer\",\"expiresIn\":900}");

        webTestClient.post().uri("/users/login")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(login)
                .exchange()
                .expectStatus().isOk()
                .expectBody().json("{\"accessToken\":\"test-token\",\"tokenType\":\"Bearer\",\"expiresIn\":900}");

        RecordedRequest loginRequest = UPSTREAM.request.get();
        assertThat(loginRequest.method()).isEqualTo("POST");
        assertThat(loginRequest.path()).isEqualTo("/users/login");
        assertThat(loginRequest.body()).isEqualTo(login);
        assertThat(loginRequest.authorization()).isNull();
    }

    @Test
    void erreursIdentitySontTransmisesSansLesTransformerEnSucces() {
        for (int status : new int[] {401, 403, 409}) {
            String body = "{\"status\":" + status + ",\"message\":\"Identity error\"}";
            UPSTREAM.status.set(status);
            UPSTREAM.responseBody.set(body);

            webTestClient.post().uri("/users/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue("{\"email\":\"user@example.invalid\",\"password\":\"wrong-password\"}")
                    .exchange()
                    .expectStatus().isEqualTo(status)
                    .expectBody().json(body);
        }
    }

    @Test
    void profilIdentitySansTokenEstRefuseAvantLeProxy() {
        webTestClient.get().uri("/users/me")
                .exchange()
                .expectStatus().isUnauthorized();
        assertThat(UPSTREAM.request.get()).isNull();
    }

    @Test
    void jwksEstPublicEtTransmisSansReecriture() {
        webTestClient.get().uri("/.well-known/jwks.json")
                .exchange()
                .expectStatus().isOk();

        assertThat(UPSTREAM.request.get().path()).isEqualTo("/.well-known/jwks.json");
    }

    @Test
    void routesCoachRenvoyent401SansTokenEt403PourRoleAdmin() throws Exception {
        webTestClient.get().uri("/api/v1/coach/recommendations")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.code").isEqualTo("UNAUTHORIZED");
        assertThat(UPSTREAM.request.get()).isNull();

        webTestClient.get().uri("/api/v1/coach/recommendations")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token("ROLE_ADMIN"))
                .exchange()
                .expectStatus().isForbidden()
                .expectBody().jsonPath("$.code").isEqualTo("FORBIDDEN");
        assertThat(UPSTREAM.request.get()).isNull();
    }

    @Test
    void indisponibiliteDuServiceCoachRetourneUneErreurStructuree503() throws Exception {
        UPSTREAM.status.set(503);

        webTestClient.get().uri("/api/v1/coach/recommendations")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token("ROLE_USER"))
                .exchange()
                .expectStatus().isEqualTo(503)
                .expectBody()
                .jsonPath("$.code").isEqualTo("SERVICE_UNAVAILABLE")
                .jsonPath("$.traceId").isNotEmpty();
    }

    private static String token(String role) throws Exception {
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject("personne@example.invalid")
                .issuer(ISSUER)
                .audience(AUDIENCE)
                .issueTime(Date.from(Instant.now().minusSeconds(5)))
                .expirationTime(Date.from(Instant.now().plusSeconds(900)))
                .claim("userId", USER_ID)
                .claim("role", role)
                .claim("status", "ACTIVE")
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
        jwt.sign(new RSASSASigner(KEYS.getPrivate()));
        return jwt.serialize();
    }

    private static KeyPair generateKeys() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    @TestConfiguration
    static class TestJwtConfiguration {
        @Bean
        @Primary
        ReactiveJwtDecoder routingTestJwtDecoder() {
            NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder
                    .withPublicKey((RSAPublicKey) KEYS.getPublic())
                    .build();
            decoder.setJwtValidator(SecurityConfig.jwtValidator(ISSUER, AUDIENCE));
            return decoder;
        }
    }

    private record RecordedRequest(String method, String path, String body, String authorization,
                                   String userId, String userRole) {
    }

    private static final class Upstream {
        private final AtomicInteger status = new AtomicInteger(200);
        private final AtomicReference<String> responseBody = new AtomicReference<>("{\"ok\":true}");
        private final AtomicReference<RecordedRequest> request = new AtomicReference<>();
        private final HttpServer server;

        private Upstream() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext("/", exchange -> {
                    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    request.set(new RecordedRequest(exchange.getRequestMethod(), exchange.getRequestURI().toString(), body,
                            exchange.getRequestHeaders().getFirst(HttpHeaders.AUTHORIZATION),
                            exchange.getRequestHeaders().getFirst("X-User-Id"),
                            exchange.getRequestHeaders().getFirst("X-User-Role")));
                    byte[] response = responseBody.get().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(status.get(), response.length);
                    exchange.getResponseBody().write(response);
                    exchange.close();
                });
                server.start();
            } catch (Exception exception) {
                throw new ExceptionInInitializerError(exception);
            }
        }

        private String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private void close() {
            server.stop(0);
        }
    }
}
