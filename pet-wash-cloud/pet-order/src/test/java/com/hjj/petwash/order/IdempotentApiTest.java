package com.hjj.petwash.order;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 下单接口的「幂等 + 并发」接口测试。
 *
 * <h3>跑之前必须满足</h3>
 * Nacos(8848) / Seata(8091) / RocketMQ(9876) / MySQL / Redis 都在跑，
 * 且 pet-order(8084)、pet-user(8081)、pet-catalog(8082)、pet-inventory(8085) 已启动。
 * 必须使用隔离的本机测试环境、20 个专用用户和库存不少于 20 的专用服务项目。
 * 本测试会创建订单且不会自动删除。
 * 默认跳过；显式设置 -DrunLiveOrderIntegration=true 后才会执行。
 *
 * <h3>三个测试对应三层保护机制</h3>
 * <ol>
 *   <li>串行重复提交      → 第二次撞 orders.uk_number      → 409</li>
 *   <li>同用户并发提交    → 用户锁或幂等校验拒绝            → 429 / 409</li>
 *   <li>不同用户并发同单  → 绕过用户锁，只剩唯一索引兜底  → 409</li>
 * </ol>
 *
 * 第 2、3 个测试的区别，就是「锁」和「唯一索引」各自管什么的最好证明。
 */
@Tag("live-integration")
@EnabledIfSystemProperty(named = "runLiveOrderIntegration", matches = "true")
class IdempotentApiTest {

    /** 运行前必须显式提供本机隔离测试环境配置。 */
    private static String base;
    private static long dishId;
    private static List<Long> userIds;

    /** 并发数 */
    private static final int CONCURRENCY = 20;

    @BeforeAll
    static void requireIsolatedLocalTestData() throws Exception {
        String target = System.getProperty("order.test.baseUrl");
        String configuredDishId = System.getProperty("order.test.dishId");
        String configuredUserIds = System.getProperty("order.test.userIds");
        assertEquals("isolated", System.getProperty("order.test.environment"),
                "运行前必须明确确认目标是隔离测试数据库：-Dorder.test.environment=isolated");
        assertNotNull(target, "必须显式设置 -Dorder.test.baseUrl，且只能指向本机隔离测试环境");
        assertNotNull(configuredDishId, "必须设置 -Dorder.test.dishId 指向专用测试服务项目");
        assertNotNull(configuredUserIds, "必须设置 -Dorder.test.userIds 提供至少 20 个专用测试用户 ID");

        URI uri = URI.create(target);
        assertEquals("http", uri.getScheme(), "测试地址必须使用本机 HTTP 服务");
        assertTrue(uri.getHost() != null && InetAddress.getByName(uri.getHost()).isLoopbackAddress(),
                "拒绝向非本机地址发送会写入订单的测试请求");
        assertTrue(uri.getPort() > 0, "测试地址必须显式包含端口");
        assertTrue(uri.getPath().isEmpty() || "/".equals(uri.getPath()), "测试地址不能包含额外路径");
        assertTrue(uri.getRawQuery() == null && uri.getRawFragment() == null && uri.getUserInfo() == null,
                "测试地址不能包含查询参数、片段或用户凭据");
        base = target.replaceAll("/+$", "");

        dishId = Long.parseLong(configuredDishId);
        assertTrue(dishId > 0, "测试服务 ID 必须为正数");
        userIds = Arrays.stream(configuredUserIds.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .map(Long::parseLong)
                .distinct()
                .collect(Collectors.toList());
        assertTrue(userIds.size() >= CONCURRENCY, "至少需要 20 个专用测试用户 ID");
        assertTrue(userIds.stream().allMatch(id -> id > 0), "测试用户 ID 必须为正数");
    }

    // ---------------------------------------------------------------
    // ① 串行重复提交：两次同样的 requestId，第二次必须被唯一索引挡住
    // ---------------------------------------------------------------
    @Test
    @DisplayName("同一 requestId 串行提交两次，只应成功一次")
    void serialDuplicateShouldReturn409() throws Exception {
        long uid = userIds.get(0);
        String requestId = uniqueId("serial");

        int first = createOrder(uid, requestId);
        int second = createOrder(uid, requestId);

        System.out.println("[串行] 第一次=" + first + "，第二次=" + second);

        assertEquals(200, first, "第一次应该成功");
        assertEquals(409, second, "第二次应该被唯一索引挡住，返回 409");
    }

    // ---------------------------------------------------------------
    // ② 同一用户 20 并发：用户锁或幂等校验拦截重复请求
    // ---------------------------------------------------------------
    @Test
    @DisplayName("同一用户 20 并发，应至多创建一单，其余被锁或幂等校验拒绝")
    void sameUserConcurrentShouldCreateAtMostOneOrder() throws Exception {
        long uid = userIds.get(0);
        String requestId = uniqueId("same-user");

        Map<Integer, Integer> codes = concurrentCreate(CONCURRENCY, i -> uid, requestId);
        System.out.println("[同用户并发] 状态码分布=" + codes);

        assertEquals(1, codes.getOrDefault(200, 0), "只应有 1 个请求成功");
        assertEquals(CONCURRENCY, codes.values().stream().mapToInt(Integer::intValue).sum(),
                "所有并发请求都应得到 HTTP 响应");
        assertTrue(codes.keySet().stream().allMatch(code -> code == 200 || code == 409 || code == 429),
                "其余请求应由用户锁或幂等校验拦截，实际=" + codes);
    }

    // ---------------------------------------------------------------
    // ③ 不同用户 20 并发、同一个 requestId：
    //    用户锁不冲突（userId 不同），只剩 orders.uk_number 兜底 → 409
    //    这就是简历里「20 并发同一 requestId：1 单成功、其余 409」的场景
    // ---------------------------------------------------------------
    @Test
    @DisplayName("不同用户并发提交同一 requestId，应只有 1 单落库，其余 409")
    void differentUsersSameRequestIdShouldReturn409() throws Exception {
        String requestId = uniqueId("multi-user");

        // 每个并发请求使用不同的专用用户，绕开用户维度锁；ID 必须属于隔离测试库。
        Map<Integer, Integer> codes = concurrentCreate(CONCURRENCY, userIds::get, requestId);
        System.out.println("[不同用户并发] 状态码分布=" + codes);

        assertEquals(1, codes.getOrDefault(200, 0), "只应有 1 单落库");

        assertEquals(CONCURRENCY, codes.values().stream().mapToInt(Integer::intValue).sum(),
                "所有并发请求都应得到 HTTP 响应");
        assertTrue(codes.keySet().stream().allMatch(code -> code == 200 || code == 409),
                "同一 requestId 只能创建一单，其余请求应由唯一键拒绝，实际=" + codes);
    }

    // ---------------------------------------------------------------
    // 工具方法
    // ---------------------------------------------------------------

    /**
     * 并发发起 N 次下单。
     *
     * @param n          并发数
     * @param userPicker 第 i 个请求用哪个 userId
     * @param requestId  全部使用同一个 requestId
     */
    private Map<Integer, Integer> concurrentCreate(int n, UserPicker userPicker, String requestId)
            throws InterruptedException {

        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch ready = new CountDownLatch(n);   // 等所有线程就位
        CountDownLatch start = new CountDownLatch(1);   // 同时放行
        CountDownLatch done = new CountDownLatch(n);

        Map<Integer, Integer> codes = new ConcurrentHashMap<>();

        for (int i = 0; i < n; i++) {
            final int idx = i;
            pool.submit(() -> {
                ready.countDown();
                try {
                    start.await();                       // 一起冲，制造真实并发
                    int code = createOrder(userPicker.pick(idx), requestId);
                    codes.merge(code, 1, Integer::sum);
                } catch (Exception e) {
                    codes.merge(-1, 1, Integer::sum);    // -1 表示请求本身失败
                } finally {
                    done.countDown();
                }
            });
        }

        try {
            boolean allReady = ready.await(10, TimeUnit.SECONDS);
            start.countDown();
            assertTrue(allReady, "并发工作线程未能按时就绪");
            assertTrue(done.await(60, TimeUnit.SECONDS), "并发请求未能按时结束");
            return codes;
        } finally {
            start.countDown();
            pool.shutdownNow();
        }
    }

    /** 调一次下单接口，返回 HTTP 状态码 */
    private int createOrder(long userId, String requestId) throws IOException {
        int slot = Math.floorMod(requestId.hashCode(), 48);
        String appointment = LocalDateTime.of(
                LocalDate.now().plusDays(30),
                LocalTime.of(slot / 2, (slot % 2) * 30))
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        String path = "/order/create"
                + "?dishId=" + dishId
                + "&count=1"
                + "&requestId=" + requestId
                + "&serviceType=1"
                + "&appointmentTime=" + URLEncoder.encode(appointment, StandardCharsets.UTF_8.name())
                + "&contactName=test"
                + "&contactPhone=13800138000"
                + "&address=test-address";

        HttpURLConnection conn = (HttpURLConnection) new URL(base + path).openConnection();
        conn.setRequestMethod("POST");
        // 身份走请求头，和网关传给下游的约定一致
        conn.setRequestProperty("X-User-Id", String.valueOf(userId));
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(20000);

        int code = conn.getResponseCode();
        // 必须把响应体读完，否则连接不释放，高并发下会卡住
        try (InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream()) {
            if (in != null) {
                byte[] buf = new byte[2048];
                while (in.read(buf) != -1) {
                    // 读掉即可
                }
            }
        } finally {
            conn.disconnect();
        }
        return code;
    }

    private String uniqueId(String tag) {
        return tag + "-" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    @FunctionalInterface
    private interface UserPicker {
        long pick(int index);
    }
}
