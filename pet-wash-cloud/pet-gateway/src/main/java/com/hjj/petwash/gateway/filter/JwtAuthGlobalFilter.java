package com.hjj.petwash.gateway.filter;

import com.hjj.petwash.gateway.utils.JwtUtil;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/**
 * JWT 全局鉴权过滤器 —— 核心产出。
 *
 * 为什么用 GlobalFilter 而不是 GatewayFilter：
 *   GlobalFilter 对所有路由生效，GatewayFilter 只能挂在某一条路由上。
 *   鉴权要对所有请求生效，所以用 GlobalFilter。
 *
 * 为什么放在网关而不是每个服务里：
 *   7 个服务各写一份 JWT 校验 = 7 份重复代码；放网关只需要校验一次，
 *   校验通过后把 userId 放进请求头往下传，业务服务直接读 header 即可。
 *
 * 注意：网关是 WebFlux 技术栈，用的是 ServerWebExchange / ServerHttpRequest / Mono，
 *      不能用 Servlet 的 HttpServletRequest。
 */
@Component
public class JwtAuthGlobalFilter implements GlobalFilter, Ordered {

    /** 与 pet-user 签发 token 时用的密钥必须完全一致 */
    private final String jwtSecret;

    public JwtAuthGlobalFilter(@Value("${pet.jwt.cloud-secret-key}") String jwtSecret) {
        if (jwtSecret.trim().getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalArgumentException("pet.jwt.cloud-secret-key requires at least 32 bytes");
        }
        this.jwtSecret = jwtSecret;
    }

    /** 白名单：这些路径不需要 token（登录 / 注册本身当然不能要求已登录） */
    private static final List<String> WHITE_LIST = Arrays.asList(
            "/api/user/login",
            "/api/user/register"
    );

    /**
     * 公开的只读接口前缀。
     *
     * 为什么需要它：C 端首页在**未登录**时就要展示服务项目和优惠券余量，
     * 而网关原先默认拦下所有 /api/**，导致首页拿不到数据、只能显示"加载失败"。
     *
     * 安全边界：只对 **GET** 放行，写操作（新增/修改/删除）仍然要 token ——
     * 否则任何人都能调 POST /api/catalog 往商品表里插数据。
     */
    private static final List<String> PUBLIC_READ_PREFIX = Arrays.asList(
            "/api/catalog/",        // 服务项目列表 / 详情
            "/api/seckill/stock/",  // 券剩余数量（营销展示）
            "/api/order/review/dish/"  // 商品评价列表（未登录也能看，提交仍需登录）
    );

    /**
     * 需要精确匹配的公开只读接口。
     *
     * /api/seckill/coupon/active 是用户端券列表，必须公开；
     * 但它的兄弟接口 /api/seckill/coupon/list 是管理端配置列表（含下架券、总库存），
     * 不能公开 —— 所以这里只能按完整路径放行，绝不能写成前缀 "/api/seckill/coupon/"。
     */
    private static final List<String> PUBLIC_READ_EXACT = Arrays.asList(
            "/api/seckill/coupon/active",
            "/api/seckill/coupon/sale"      // C 端秒杀列表（含未开始/已结束）
    );

    private boolean isPublicRead(String method, String path) {
        if (!"GET".equalsIgnoreCase(method)) {
            return false;
        }
        if (PUBLIC_READ_EXACT.contains(path)) {
            return true;
        }
        for (String prefix : PUBLIC_READ_PREFIX) {
            if (path.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    static boolean isInternal(String path) {
        return path.startsWith("/api/seckill/internal/")
                || path.equals("/api/seckill/internal")
                || path.matches("/api/inventory/(deduct|restore)/?");
    }

    static boolean requiresAdmin(String method, String path, String userId) {
        boolean get = "GET".equalsIgnoreCase(method);
        String normalized = path.replaceFirst("/$", "");
        if (normalized.equals("/api/user") || normalized.startsWith("/api/user/")) {
            return !(get && normalized.equals("/api/user/" + userId));
        }
        if (normalized.equals("/api/catalog") || normalized.startsWith("/api/catalog/")) {
            return !get;
        }
        return normalized.equals("/api/order/admin") || normalized.startsWith("/api/order/admin/")
                || normalized.equals("/api/order/stats") || normalized.equals("/api/order/lock-demo")
                || normalized.equals("/api/inventory/replenish")
                || normalized.equals("/api/report") || normalized.startsWith("/api/report/")
                || normalized.equals("/api/notification") || normalized.startsWith("/api/notification/")
                || normalized.equals("/api/seckill/coupon") || normalized.startsWith("/api/seckill/coupon/")
                || normalized.startsWith("/api/seckill/preheat/") || normalized.startsWith("/api/seckill/reset/");
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {

        String path = exchange.getRequest().getURI().getPath();
        if (!path.matches("/api/[A-Za-z0-9_/-]+") || path.contains("//") || isInternal(path)) {
            return reject(exchange, HttpStatus.FORBIDDEN, "接口不可访问");
        }
        String method = exchange.getRequest().getMethodValue();
        ServerHttpRequest cleanRequest = exchange.getRequest().mutate().headers(headers -> {
            headers.remove("X-User-Id");
            headers.remove("X-Username");
            headers.remove("X-Internal-Token");
            headers.remove("TX_XID");
        }).build();
        exchange = exchange.mutate().request(cleanRequest).build();

        // ① 白名单直接放行；公开只读接口（GET）也放行
        if (("POST".equals(method) && WHITE_LIST.contains(path)) || isPublicRead(method, path)) {
            return chain.filter(exchange);
        }

        // ② 从请求头取 token，兼容两种写法：
        //    token: xxx                  —— 自定义头（本项目各接口文档用的）
        //    Authorization: Bearer xxx   —— HTTP 标准写法（Postman 的 Authorization 标签默认用这个）
        String token = exchange.getRequest().getHeaders().getFirst("token");
        if (token == null || token.trim().isEmpty()) {
            String authorization = exchange.getRequest().getHeaders().getFirst("Authorization");
            if (authorization != null && !authorization.trim().isEmpty()) {
                // 带 "Bearer " 前缀就去掉前缀，裸 token 直接用
                token = authorization.trim().startsWith("Bearer ")
                        ? authorization.trim().substring(7).trim()
                        : authorization.trim();
            }
        }
        if (token == null || token.trim().isEmpty()) {
            return unauthorized(exchange, "未登录，请先登录获取 token");
        }

        // ③ 校验签名与有效期
        //    异常按"可解释的原因"分类捕获，不要用 catch (Exception)：
        //    宽泛捕获会把 NPE、配置错误这类真 bug 也伪装成"token 无效"，
        //    用户去重新登录，开发却在日志里找不到任何线索。
        Claims claims;
        try {
            claims = JwtUtil.parseJWT(jwtSecret, token);
        } catch (ExpiredJwtException e) {
            // 过期是正常业务场景：用户只需重新登录，不是攻击
            return unauthorized(exchange, "token 已过期，请重新登录");
        } catch (JwtException | IllegalArgumentException e) {
            // 签名不对 / 格式非法 / 非法参数：都归为「无效」
            return unauthorized(exchange, "token 无效");
        }

        // ④ 校验通过：把用户信息塞进请求头，传给下游服务
        //    业务服务里用 @RequestHeader("X-User-Id") 就能直接拿到，不用再解析 token
        String userId = String.valueOf(claims.get("userId"));
        if (!userId.matches("[1-9][0-9]*")) {
            return unauthorized(exchange, "token 缺少用户身份");
        }
        if (requiresAdmin(method, path, userId) && !"ADMIN".equals(claims.get("role"))) {
            return reject(exchange, HttpStatus.FORBIDDEN, "此操作需要管理员权限");
        }
        ServerHttpRequest mutated = exchange.getRequest().mutate()
                .header("X-User-Id", userId)
                .header("X-Username", String.valueOf(claims.get("username")))
                .build();

        return chain.filter(exchange.mutate().request(mutated).build());
    }

    /** 直接返回 401 JSON，不再往下转发 */
    private Mono<Void> unauthorized(ServerWebExchange exchange, String msg) {
        return reject(exchange, HttpStatus.UNAUTHORIZED, msg);
    }

    private Mono<Void> reject(ServerWebExchange exchange, HttpStatus status, String msg) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().add("Content-Type", "application/json;charset=UTF-8");
        byte[] bytes = ("{\"code\":" + status.value() + ",\"msg\":\"" + msg + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    /**
     * 值越小优先级越高。设为 -100 保证鉴权在路由转发之前执行。
     */
    @Override
    public int getOrder() {
        return -100;
    }
}
