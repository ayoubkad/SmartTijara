package com.smarttijara.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.smarttijara.config.GatewaySecurityProperties;
import com.smarttijara.exception.ApiProblemFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Exercises the actual Lua script and concurrent requests against disposable Redis. */
@Testcontainers
class RateLimitRedisIntegrationTest {
    @Container static final GenericContainer<?> redisContainer = new GenericContainer<>("redis:7.2.5-alpine3.20")
            .withExposedPorts(6379);
    private static LettuceConnectionFactory connections;
    private static StringRedisTemplate redis;
    private final RateLimitTestSupport.MutableClock clock = new RateLimitTestSupport.MutableClock();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final JwtUtils jwt = mock(JwtUtils.class);
    private final UUID sellerId = UUID.randomUUID();
    private RateLimitFilter filter;

    @BeforeAll
    static void connect() {
        connections = new LettuceConnectionFactory(redisContainer.getHost(), redisContainer.getMappedPort(6379));
        connections.afterPropertiesSet();
        redis = new StringRedisTemplate(connections);
        redis.afterPropertiesSet();
    }

    @AfterAll static void disconnect() { connections.destroy(); }
    @BeforeEach void setup() {
        try (var connection = connections.getConnection()) { connection.serverCommands().flushDb(); }
        filter = RateLimitTestSupport.filter(redis, jwt, clock, meters);
    }
    @AfterEach void cleanup() { SecurityContextHolder.clearContext(); meters.close(); }

    @ParameterizedTest
    @EnumSource(SellerPlanResolver.SellerPlan.class)
    void commercialPlansHaveTheSameDashboardCapacityAndRefill(SellerPlanResolver.SellerPlan plan) throws Exception {
        redis.opsForValue().set("rate-limit-test:plan:" + sellerId, plan.name());
        for (int index = 0; index < 25; index++) assertStatus(sellerId, "GET", "/api/products", 200);
        assertStatus(sellerId, "GET", "/api/products", 429);
        clock.advance(Duration.ofSeconds(1));
        for (int index = 0; index < 10; index++) assertStatus(sellerId, "GET", "/api/products", 200);
        assertStatus(sellerId, "GET", "/api/products", 429);
        clock.advance(Duration.ofHours(1));
        for (int index = 0; index < 25; index++) assertStatus(sellerId, "GET", "/api/products", 200);
        assertStatus(sellerId, "GET", "/api/products", 429);
    }

    @Test
    void exhaustedDashboardDoesNotBlockSseWhatsAppOrAnotherSeller() throws Exception {
        for (int index = 0; index < 25; index++) assertStatus(sellerId, "GET", "/api/conversations/counts", 200);
        assertStatus(sellerId, "GET", "/api/auth/profile", 429);
        assertStatus(sellerId, "GET", "/api/conversations/stream", 200);
        assertStatus(sellerId, "POST", "/api/auth/whatsapp/reconnect", 200);
        assertStatus(UUID.randomUUID(), "GET", "/api/auth/profile", 200);
        assertThat(redis.getExpire(RateLimitTestSupport.PREFIX + ":dashboard:" + sellerId)).isBetween(7190L, 7200L);
    }

    @Test
    void actionAliasesShareTheSameBoundedBudgetAndCannotBeUsedToEscapeIt() throws Exception {
        String[] aliases = {"/api/auth/whatsapp/reconnect", "/api/auth/whatsapp/disconnect",
                "/api/auth/whatsapp/onboarding/retry", "/api/whatsapp/onboarding/" + sellerId + "/retry"};
        for (int index = 0; index < 5; index++) assertStatus(sellerId, "POST", aliases[index % aliases.length], 200);
        for (String alias : aliases) assertStatus(sellerId, "POST", alias, 429);
        assertStatus(sellerId, "GET", "/api/auth/whatsapp/onboarding", 200);
        assertStatus(sellerId, "GET", "/api/whatsapp/onboarding/" + sellerId, 200);
        clock.advance(Duration.ofSeconds(1));
        assertStatus(sellerId, "POST", aliases[0], 200);
        assertStatus(sellerId, "POST", aliases[1], 429);
    }

    @Test
    void handshakesAreBoundedSeparatelyAndAsyncDispatchDoesNotConsumeAnotherToken() throws Exception {
        for (int index = 0; index < 10; index++) assertStatus(sellerId, "GET", "/api/conversations/stream", 200);
        assertStatus(sellerId, "GET", "/api/conversations/stream", 429);
        MockHttpServletRequest async = new MockHttpServletRequest("GET", "/api/conversations/stream");
        async.setDispatcherType(jakarta.servlet.DispatcherType.ASYNC);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(async, response, (req, res) -> ((jakarta.servlet.http.HttpServletResponse) res).setStatus(200));
        assertThat(response.getStatus()).isEqualTo(200);
        clock.advance(Duration.ofSeconds(1));
        assertStatus(sellerId, "GET", "/api/conversations/stream", 200);
        assertStatus(sellerId, "GET", "/api/conversations/stream", 429);
    }

    @Test
    void concurrentRedisRequestsNeverExceedTheBurstCapacity() throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<Integer>> requests = java.util.stream.IntStream.range(0, 100)
                    .mapToObj(index -> (Callable<Integer>) () -> {
                        start.await();
                        return RateLimitTestSupport.request(filter, sellerId, "GET", "/api/products").getStatus();
                    }).toList();
            var pending = requests.stream().map(workers::submit).toList();
            start.countDown();
            List<Integer> statuses = new java.util.ArrayList<>();
            for (var task : pending) statuses.add(task.get(20, java.util.concurrent.TimeUnit.SECONDS));
            assertThat(statuses.stream().filter(status -> status == 200).count()).isEqualTo(25);
            assertThat(statuses.stream().filter(status -> status == 429).count()).isEqualTo(75);
        }
    }

    @Test
    void cookieAndBearerAuthenticationUseTheSameVerifiedIdentityBucketsWhileQueryTokenIsRejected() throws Exception {
        PublicRouteMatcher publicRoutes = mock(PublicRouteMatcher.class);
        GatewaySecurityProperties security = new GatewaySecurityProperties(List.of(), "X-Tenant-Id", "X-Seller-Id", "X-Request-Id",
                new GatewaySecurityProperties.InternalApiProperties("X-Internal-Secret", "synthetic-secret-at-least-32-bytes-long"),
                new GatewaySecurityProperties.JwtProperties("synthetic-jwt-secret", "smarttijara", "sellerId", "roles"), null);
        JwtAuthFilter authentication = new JwtAuthFilter(jwt, publicRoutes,
                new ApiProblemResponseWriter(new ObjectMapper().findAndRegisterModules(), new ApiProblemFactory(clock)), security, meters);
        when(jwt.decode("synthetic-token")).thenReturn(new AuthenticatedSeller(sellerId, "synthetic@example.test", Set.of("SELLER")));
        for (boolean cookie : List.of(true, false)) {
            MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/conversations/stream");
            if (cookie) request.setCookies(new jakarta.servlet.http.Cookie("jwt", "synthetic-token"));
            else request.addHeader("Authorization", "Bearer synthetic-token");
            MockHttpServletResponse response = new MockHttpServletResponse();
            authentication.doFilter(request, response, (req, res) -> filter.doFilter(req, res, (ignoredReq, ignoredRes) -> {}));
            assertThat(response.getStatus()).isEqualTo(200);
            SecurityContextHolder.clearContext();
        }
        MockHttpServletRequest queryTokenReq = new MockHttpServletRequest("GET", "/api/conversations/stream");
        queryTokenReq.setParameter("access_token", "synthetic-token");
        MockHttpServletResponse queryTokenRes = new MockHttpServletResponse();
        authentication.doFilter(queryTokenReq, queryTokenRes, (req, res) -> filter.doFilter(req, res, (ignoredReq, ignoredRes) -> {}));
        assertThat(queryTokenRes.getStatus()).isEqualTo(401);

        assertThat(redis.opsForValue().get(RateLimitTestSupport.PREFIX + ":sse:" + sellerId)).isEqualTo("8");
        assertThat(redis.hasKey(RateLimitTestSupport.PREFIX + ":anonymous:127.0.0.1")).isFalse();
    }

    private void assertStatus(UUID id, String method, String path, int status) throws Exception {
        assertThat(RateLimitTestSupport.request(filter, id, method, path).getStatus()).isEqualTo(status);
    }
}
