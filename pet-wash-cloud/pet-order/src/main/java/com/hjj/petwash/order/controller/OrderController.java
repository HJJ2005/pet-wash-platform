package com.hjj.petwash.order.controller;

import com.alibaba.csp.sentinel.annotation.SentinelResource;
import com.alibaba.csp.sentinel.slots.block.BlockException;
import com.alibaba.csp.sentinel.slots.block.degrade.DegradeException;
import com.alibaba.csp.sentinel.slots.block.flow.FlowException;
import com.hjj.petwash.order.dto.BookingDTO;
import com.hjj.petwash.order.exception.BusinessException;
import com.hjj.petwash.order.lock.OrderLock;
import com.hjj.petwash.order.service.OrderService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import javax.annotation.Resource;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 下单接口。
 *
 * 四处加固：
 *   1. GET → POST：下单是写操作，GET 语义上应该是幂等只读，
 *      会被浏览器预取、网关重试、爬虫爬到，等于给了别人一个重复下单的入口。
 *   2. exceptionsToIgnore = BusinessException.class：
 *      业务失败（参数错、库存不足、重复提交）不走 fallback，
 *      直接抛给 GlobalExceptionHandler 转成 4xx，语义才对。
 *   3. 新增 requestId：幂等键，同一请求号只会成功一次。
 *   4. fail 参数受配置开关控制，生产环境关掉，避免留一个「谁都能让下单失败」的后门。
 */
@Slf4j
@RestController
@RequestMapping("/order")
public class OrderController {

    @Resource
    private OrderService orderService;

    @Resource
    private OrderLock orderLock;

    /**
     * 演示开关：只有开着才允许 fail=true 生效。
     * 默认 false —— 生产环境即使有人传 fail=true 也不会真的抛异常。
     */
    @Value("${pet.order.mock-fail-enabled:false}")
    private boolean mockFailEnabled;

    /**
     * 取当前登录人，并做合法性校验。
     *
     * 为什么不能再信 query 里的 ?userId=：
     * 网关验完 token 后会把 userId 写进 X-User-Id 请求头，那才是唯一可信来源。
     * 如果这里还接受 ?userId=2，一个正常用户改个参数就能以别人身份下单/支付。
     *
     * 为什么要手动校验而不是 required=true：
     * 漏传时 Spring 抛 MissingRequestHeaderException，会被兜底成 500，
     * 前端只会看到「服务内部错误」，而真实原因是「没登录」。
     */
    private Long currentUser(Long loginUserId) {
        if (loginUserId == null || loginUserId <= 0) {
            throw new BusinessException(401, "登录状态已失效，请重新登录");
        }
        return loginUserId;
    }

    /**
     * 订单维度的并发锁。
     *
     * ## 为什么 pay / refund / advance 也要加锁
     * create 按「用户」加锁，锁住的是「这个用户正在下单」这件事。
     * 但支付、退款、状态流转针对的是**同一张订单**，它们的竞争关系不同：
     *   - 用户点了支付，同时又点了取消（或管理端同时发货）
     *   - 用户连点两次退款
     *   - 两个管理员同时点「发货」
     *
     * 没有锁时，虽然 SQL 的 `WHERE status = ?` 能挡住重复流转，
     * 但会出现危险的中间态：退款接口已经退完券、更新完库存，
     * 支付接口那边刚好把状态改成「已付款」—— 订单显示已付款，券却退回来了。
     *
     * 锁的 key 用 order:{id} 而不是 user:{id}：粒度更细，
     * 用户同一时间操作两张不同订单不该被拦（比如同时给两只猫下单）。
     */
    private Map<String, Object> withOrderLock(Long orderId, String action, java.util.function.Supplier<Map<String, Object>> call) {
        String lockKey = "order:" + orderId;
        if (!orderLock.tryLock(lockKey, 0)) {
            log.warn("订单 {} 正在被处理，拒绝并发的 {} 请求", orderId, action);
            throw new BusinessException(429, "该订单正在处理中，请稍后重试");
        }
        try {
            return call.get();
        } finally {
            orderLock.unlock(lockKey);
        }
    }

    /**
     * POST /order/create?dishId=1&count=2[&requestId=xxx][&userCouponId=301][&serviceType=1]
     *                     [&appointmentTime=2026-10-21T14:00][&contactName=张三]
     *                     [&contactPhone=13800000001][&address=xx小区][&remark=...]
     *
     * 用户身份来自 X-User-Id 头（网关写入），不接受前端传参。
     * userCouponId 是 user_coupon.id（用户抢到的那张券），不是 coupon.id（券配置）。
     */
    @PostMapping("/create")
    @SentinelResource(value = "createOrder", blockHandler = "createBlocked",
            fallback = "createFallback", exceptionsToIgnore = BusinessException.class)
    public Map<String, Object> create(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId,
                                      @RequestParam("dishId") Long dishId,
                                      @RequestParam("count") Integer count,
                                      @RequestParam(value = "requestId", required = false) String requestId,
                                      @RequestParam(value = "userCouponId", required = false) Long userCouponId,
                                      @RequestParam(value = "serviceType", required = false) Integer serviceType,
                                      @RequestParam(value = "appointmentTime", required = false) String appointmentTime,
                                      @RequestParam(value = "contactName", required = false) String contactName,
                                      @RequestParam(value = "contactPhone", required = false) String contactPhone,
                                      @RequestParam(value = "address", required = false) String address,
                                      @RequestParam(value = "remark", required = false) String remark,
                                      @RequestParam(value = "fail", defaultValue = "false") Boolean fail) {
        Long userId = currentUser(loginUserId);

        BookingDTO booking = new BookingDTO();
        booking.setServiceType(serviceType);
        booking.setAppointmentTime(appointmentTime);
        booking.setContactName(contactName);
        booking.setContactPhone(contactPhone);
        booking.setAddress(address);
        booking.setRemark(remark);

        // 同一用户的并发下单先串行化。
        // 抢不到锁说明这个用户已经有一个下单请求在处理，立刻拒绝，
        // 不让他进来重复走「查用户 → 扣库存 → 写订单」这条昂贵链路。
        String lockKey = "user:" + userId;
        if (!orderLock.tryLock(lockKey, 0)) {
            log.warn("用户 {} 有下单请求正在处理，拒绝并发请求", userId);
            throw new BusinessException(429, "您有下单请求正在处理中，请勿重复提交");
        }

        try {
            boolean doFail = Boolean.TRUE.equals(fail);
            if (doFail && !mockFailEnabled) {
                log.warn("收到 fail=true 但 mock-fail 开关未开启，已忽略（userId={}）", userId);
                doFail = false;
            }
            return orderService.createOrder(userId, dishId, count, requestId, userCouponId, booking, doFail);
        } finally {
            orderLock.unlock(lockKey);
        }
    }

    /**
     * 我的订单（C 端，只能看自己的）。
     *
     * GET /order/list?page=1&size=10&status=1
     *
     * userId 固定取 X-User-Id，不接受传参 —— 传了也不能用别人的。
     * 路径匹配提醒：字面量 /list 优先级高于 /{id}，
     * 所以 /order/list 不会被当成 id="list" 去解析成 Long。
     */
    @GetMapping("/list")
    public Map<String, Object> list(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId,
                                    @RequestParam(value = "page", defaultValue = "1") Integer page,
                                    @RequestParam(value = "size", defaultValue = "10") Integer size,
                                    @RequestParam(value = "status", required = false) Integer status) {
        return orderService.page(currentUser(loginUserId), status, page, size);
    }

    /**
     * 订单列表（管理端，可按任意用户 / 状态筛选）。
     *
     * GET /order/admin/list?page=1&size=10&userId=1&status=1
     *
     * 为什么单独开一个接口：C 端的 /order/list 强制用登录人身份，
     * 管理员要查看所有订单就必须另走一条路径。这条路径是「管理能力」，
     * 网关只允许管理员进入后台接口。
     */
    @GetMapping("/admin/list")
    public Map<String, Object> adminList(@RequestParam(value = "page", defaultValue = "1") Integer page,
                                         @RequestParam(value = "size", defaultValue = "10") Integer size,
                                         @RequestParam(value = "userId", required = false) Long userId,
                                         @RequestParam(value = "status", required = false) Integer status) {
        return orderService.page(userId, status, page, size);
    }

    /**
     * 管理端概览统计（图表数据源）。
     *
     * GET /order/stats
     *
     * 同样要注意路径顺序：/stats 是字面量，写在 /{id} 之前更直观，
     * 虽然 Spring 本身优先匹配字面量，但别让读代码的人去猜。
     */
    @GetMapping("/stats")
    public Map<String, Object> stats() {
        return orderService.stats();
    }

    /**
     * 门店预约日历（管理端）。
     *
     * GET /order/admin/appointments?date=2026-11-19
     * date 不传时默认查询今天，返回按预约时间排序的服务安排。
     */
    @GetMapping("/admin/appointments")
    public Map<String, Object> appointments(
            @RequestParam(value = "date", required = false) String date) {
        LocalDate target = LocalDate.now();
        if (date != null && !date.trim().isEmpty()) {
            try {
                target = LocalDate.parse(date.trim());
            } catch (DateTimeParseException e) {
                throw new BusinessException(400, "date 格式应为 yyyy-MM-dd");
            }
        }
        return orderService.appointmentCalendar(target);
    }

    /**
     * 订单详情（C 端，只能看自己的）。
     *
     * GET /order/{id}
     *
     * 必须校验归属：订单详情里有下单时间和金额，虽然不算敏感，
     * 但能看到别人的订单就已经是越权了。
     */
    @GetMapping("/{id}")
    public Map<String, Object> detail(@PathVariable("id") Long id,
                                      @RequestHeader(value = "X-User-Id", required = false) Long loginUserId) {
        Long userId = currentUser(loginUserId);
        Map<String, Object> order = orderService.detail(id);

        Object owner = order.get("userId");
        if (owner != null && !String.valueOf(owner).equals(String.valueOf(userId))) {
            throw new BusinessException(403, "不能查看别人的订单");
        }
        return order;
    }

    /** 订单详情（管理端，可查任意订单） */
    @GetMapping("/admin/{id}")
    public Map<String, Object> adminDetail(@PathVariable("id") Long id) {
        return orderService.detail(id);
    }

    /**
     * 推进订单状态（管理端）。
     *
     * POST /order/admin/{id}/advance?action=accept|start|service-complete|complete|cancel
     *
     * 注意这里**不校验登录身份归属**：管理员操作的是别人的订单。
     * 管理员身份由网关按角色校验。
     *
     * action 用动作名而不是目标状态，是为了防止非法流转 ——
     * 如果允许前端传 toStatus，就能出现「待付款直接跳已完成」。
     */
    @PostMapping("/admin/{id}/advance")
    public Map<String, Object> advance(@PathVariable("id") Long id,
                                       @RequestParam("action") String action) {
        return withOrderLock(id, "状态流转", () -> "cancel".equals(action.trim())
                ? orderService.cancelByMerchant(id) : orderService.advance(id, action));
    }

    /**
     * 支付订单（模拟支付）。
     *
     * POST /order/{id}/pay
     *
     * 真实支付要接第三方渠道、异步回调、对账与退款，这里只实现
     * 「用户点确认支付」这一步：待付款(1) -> 已付款(2)，并记录支付时间。
     *
     * 幂等：重复支付返回当前订单，不报错（用户连点两次很正常）。
     * 身份取 X-User-Id，支付别人的单会被 Service 里的归属校验挡住。
     */
    @PostMapping("/{id}/pay")
    @SentinelResource(value = "payOrder", fallback = "payFallback",
            exceptionsToIgnore = BusinessException.class)
    public Map<String, Object> pay(@PathVariable("id") Long id,
                                   @RequestHeader(value = "X-User-Id", required = false) Long loginUserId) {
        Long userId = currentUser(loginUserId);
        return withOrderLock(id, "支付", () -> orderService.pay(id, userId));
    }

    /**
     * 用户主动取消订单（仅限待付款）。
     *
     * POST /order/{id}/cancel?reason=不想要了
     *
     * 和退款的区别：这里没付过钱，所以不涉及退钱，只还名额和退券。
     * 已付款的订单想反悔要走 /refund。
     */
    @PostMapping("/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable("id") Long id,
                                      @RequestHeader(value = "X-User-Id", required = false) Long loginUserId,
                                      @RequestParam(value = "reason", required = false) String reason) {
        Long userId = currentUser(loginUserId);
        return withOrderLock(id, "取消", () -> orderService.cancelByUser(id, userId, reason));
    }

    /**
     * 只读退款资格查询，不会提交退款；真正提交时仍由退款接口重新校验状态。
     */
    @GetMapping("/{id}/refund-eligibility")
    public Map<String, Object> refundEligibility(
            @PathVariable("id") Long id,
            @RequestHeader(value = "X-User-Id", required = false) Long loginUserId) {
        return orderService.refundEligibility(id, currentUser(loginUserId));
    }

    /**
     * 申请退款。
     *
     * POST /order/{id}/refund?reason=临时有事去不了
     *
     * 待服务(2) / 服务中(3) 可退，会同时退掉优惠券和服务名额。
     * 待确认 / 服务已完成不接受退款。
     */
    @PostMapping("/{id}/refund")
    public Map<String, Object> refund(@PathVariable("id") Long id,
                                      @RequestHeader(value = "X-User-Id", required = false) Long loginUserId,
                                      @RequestParam(value = "reason", required = false) String reason) {
        Long userId = currentUser(loginUserId);
        return withOrderLock(id, "退款", () -> orderService.refund(id, userId, reason));
    }

    /** 支付链路的技术故障兜底（业务异常不会走到这里） */
    public Map<String, Object> payFallback(Long id, Long userId, Throwable t) {
        log.error("支付调用链异常 orderId={}", id, t);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", false);
        result.put("code", 500);
        result.put("message", "支付失败，请稍后重试");
        setHttpStatus(500);
        return result;
    }

    /**
     * 演示接口：持锁 N 秒，用来观察锁互斥 / leaseTime 到期 / 看门狗续期。
     *
     * GET /order/lock-demo?key=demo1&seconds=8&lease=0
     *   lease=0（默认）→ 看门狗模式，锁一直续期直到方法结束
     *   lease>0        → 固定租约，到点自动释放（不管业务跑没跑完）
     *
     * 返回值里的 heldSeconds 是实际持有时间，被拒时 locked=false。
     */
    @GetMapping("/lock-demo")
    public Map<String, Object> lockDemo(@RequestParam(value = "key", defaultValue = "demo1") String key,
                                        @RequestParam(value = "seconds", defaultValue = "5") Long seconds,
                                        @RequestParam(value = "lease", defaultValue = "0") Long lease) {
        Map<String, Object> result = new LinkedHashMap<>();
        boolean locked = orderLock.tryLock(key, lease);
        result.put("locked", locked);
        result.put("key", key);
        result.put("lease", lease);
        result.put("thread", Thread.currentThread().getName());

        if (!locked) {
            result.put("message", "锁已被占用，本次未获得锁");
            return result;
        }

        long start = System.currentTimeMillis();
        try {
            Thread.sleep(seconds * 1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            orderLock.unlock(key);
        }
        result.put("heldSeconds", (System.currentTimeMillis() - start) / 1000.0);
        result.put("message", "持锁 " + seconds + " 秒后正常释放");
        return result;
    }

    /**
     * 限流 / 熔断兜底。
     * 签名规则：与原方法参数列表完全一致（新增的 requestId 也要跟着加），
     * 末尾多一个 BlockException，返回值类型相同，方法必须 public。
     */
    public Map<String, Object> createBlocked(Long userId, Long dishId, Integer count,
                                             String requestId, Long userCouponId,
                                             Integer serviceType, String appointmentTime,
                                             String contactName, String contactPhone,
                                             String address, String remark,
                                             Boolean fail, BlockException ex) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", false);

        if (ex instanceof DegradeException) {
            result.put("code", 503);
            result.put("message", "库存服务暂时不稳定，已触发熔断保护，请稍后重试");
            setHttpStatus(503);
        } else if (ex instanceof FlowException) {
            result.put("code", 429);
            result.put("message", "当前下单人数较多，请稍后再试");
            setHttpStatus(429);
        } else {
            result.put("code", 429);
            result.put("message", "请求被拦截，请稍后重试");
            setHttpStatus(429);
        }

        result.put("blockedBy", ex.getClass().getSimpleName());
        return result;
    }

    /**
     * 技术故障兜底（Feign 超时、库存服务 500、数据库不可用……）。
     *
     * 业务异常不会走到这里（exceptionsToIgnore 已经把它排除掉），
     * 所以每一种情况都值得记 error 日志 + 堆栈，否则线上就是黑盒。
     */
    public Map<String, Object> createFallback(Long userId, Long dishId, Integer count,
                                              String requestId, Long userCouponId,
                                              Integer serviceType, String appointmentTime,
                                              String contactName, String contactPhone,
                                              String address, String remark,
                                              Boolean fail, Throwable t) {
        log.error("下单调用链异常 userId={} dishId={} count={}", userId, dishId, count, t);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", false);
        result.put("code", 500);
        result.put("message", "下单失败，请稍后重试");
        result.put("error", t.getClass().getSimpleName());
        setHttpStatus(500);
        return result;
    }

    /**
     * 把 HTTP 状态码和 body 里的 code 对齐。
     *
     * blockHandler 的返回值必须是 Map（和原方法一致），不能用 ResponseEntity，
     * 也没法加 @ResponseStatus，只能手动设置。
     */
    private void setHttpStatus(int status) {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (attrs instanceof ServletRequestAttributes) {
            ((ServletRequestAttributes) attrs).getResponse().setStatus(status);
        }
    }
}
