package com.hjj.petwash.seckill.controller;

import com.hjj.petwash.seckill.dto.CouponForm;
import com.hjj.petwash.seckill.exception.SeckillException;
import com.hjj.petwash.seckill.service.SeckillService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 秒杀接口。
 *
 * 路径说明（网关转发时 StripPrefix=1，所以外部访问是 /api/seckill/**）：
 *   POST /seckill/{couponId}?userId=1      抢券（唯一的热点接口）
 *   POST /seckill/preheat/{couponId}       预热（活动开始前调一次）
 *   GET  /seckill/stock/{couponId}         Redis 实时余量
 *   GET  /seckill/my?userId=1              我抢到的券（查库）
 *   GET  /seckill/detail/{couponId}        活动详情
 */
@Slf4j
@RestController
@RequestMapping("/seckill")
public class SeckillController {

    @Resource
    private SeckillService seckillService;

    /** 重置接口开关，默认关闭（仅本地压测用） */
    @Value("${pet.seckill.reset-enabled:false}")
    private boolean resetEnabled;

    /**
     * 内部调用密钥：order 服务调券核销/回滚时必须带上。
     *
     * 为什么需要：这两个接口不过网关，拿不到 X-User-Id，
     * 而它们能直接改变券状态，必须有一道独立于 JWT 的防线。
     */
    @Value("${pet.seckill.internal-token:pet-wash-internal}")
    private String secretKey;

    /**
     * 取当前登录人。
     *
     * 身份只认 X-User-Id 请求头（网关验完 token 写入）。
     * 之前这里用的是 ?userId= 参数，那是客户端可控的 —— 改成别人的 id
     * 就能抢走他的券、看到他的券。
     */
    private Long currentUser(Long loginUserId) {
        if (loginUserId == null || loginUserId <= 0) {
            throw new SeckillException(401, "登录状态已失效，请重新登录");
        }
        return loginUserId;
    }

    /**
     * 抢购。
     *
     * POST /seckill/{couponId}
     *
     * 本服务不解析 JWT，身份由网关在 X-User-Id 头里给到。
     */
    @PostMapping("/{couponId}")
    public Map<String, Object> seckill(@PathVariable("couponId") Long couponId,
                                       @RequestHeader(value = "X-User-Id", required = false) Long loginUserId) {
        return seckillService.seckill(currentUser(loginUserId), couponId);
    }

    @PostMapping("/preheat/{couponId}")
    public Map<String, Object> preheat(@PathVariable("couponId") Long couponId) {
        return seckillService.preheat(couponId);
    }

    @GetMapping("/stock/{couponId}")
    public Map<String, Object> stock(@PathVariable("couponId") Long couponId) {
        return seckillService.stock(couponId);
    }

    @GetMapping("/my")
    public Map<String, Object> my(@RequestHeader(value = "X-User-Id", required = false) Long loginUserId) {
        return seckillService.myCoupons(currentUser(loginUserId));
    }

    @GetMapping("/detail/{couponId}")
    public Map<String, Object> detail(@PathVariable("couponId") Long couponId) {
        return seckillService.detail(couponId);
    }

    /**
     * 压测重置：清空这张券的发放记录和 Redis 状态，再重新预热。
     *
     * 受 pet.seckill.reset-enabled 开关保护，默认关闭。
     * 生产环境必须保持 false —— 券是用户资产，删记录等于没收。
     */
    @PostMapping("/reset/{couponId}")
    public Map<String, Object> reset(@PathVariable("couponId") Long couponId) {
        if (!resetEnabled) {
            throw new SeckillException(403, "重置接口未开启，请设置 pet.seckill.reset-enabled=true");
        }
        return seckillService.reset(couponId);
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("service", "pet-seckill");
        result.put("status", "UP");
        return result;
    }

    // ==================================================================
    // C 端：可领取的券列表（公开接口）
    //
    // 和下面的 /coupon/list 是两回事：
    //   /coupon/active → 用户端用，只返回上架且有效期内的券，不要 token
    //   /coupon/list   → 管理端用，返回全部配置（含下架/过期），要 token
    // ==================================================================

    @GetMapping("/coupon/active")
    public List<Map<String, Object>> activeCoupons() {
        return seckillService.activeCoupons();
    }

    /**
     * 秒杀列表：所有上架券（含未开始 / 进行中 / 已结束）+ 实时库存。
     *
     * 用户端优惠页用这个，才能做出倒计时和抢购进度。
     * /coupon/active 保留给「只想要现在能领的」场景。
     */
    @GetMapping("/coupon/sale")
    public List<Map<String, Object>> saleCoupons() {
        return seckillService.saleCoupons();
    }

    // ==================================================================
    // 下单抵扣：券的查询 / 核销 / 回滚
    //
    // 主要调用方是 order 服务（Feign 直连，不经网关）。
    // 前端也用它来做「下单页展示可用券」。
    // ==================================================================

    @GetMapping("/user-coupon/available")
    public List<Map<String, Object>> availableUserCoupons(
            @RequestHeader(value = "X-User-Id", required = false) Long loginUserId,
            @RequestParam(value = "amount", required = false) BigDecimal amount) {
        return seckillService.availableUserCoupons(currentUser(loginUserId), amount);
    }

    /**
     * 支付购券款（模拟支付）。
     *
     * POST /seckill/user-coupon/pay?couponNo=xxx&userId=1
     *
     * 券是花钱买的：抢到只是拿到资格，付款后 pay_status 才变 1，之后才能抵扣。
     * 入参用券码而不是 id —— 抢券走异步落库，前端手上只有 couponNo。
     */
    @PostMapping("/user-coupon/pay")
    public Map<String, Object> payUserCoupon(
            @RequestParam("couponNo") String couponNo,
            @RequestHeader(value = "X-User-Id", required = false) Long loginUserId) {
        return seckillService.payUserCoupon(couponNo, currentUser(loginUserId));
    }

    /**
     * 内部接口：核销用户券。
     *
     * POST /seckill/internal/user-coupon/use
     *
     * 路径和鉴权说明：
     *   这个接口只有 order 服务会调（Feign 直连，不过网关），所以拿不到 X-User-Id。
     *   它比 C 端接口更危险 —— 能直接把券核销掉。因此必须校验内部密钥，
     *   否则任何拿到普通 token 的人都能直接调它，把自己的券提前核销掉。
     */
    @PostMapping("/internal/user-coupon/use")
    public Map<String, Object> useUserCoupon(
            @RequestParam("userCouponId") Long userCouponId,
            @RequestParam("userId") Long userId,
            @RequestParam("orderNo") String orderNo,
            @RequestParam(value = "amount", required = false) BigDecimal amount,
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken) {
        requireInternal(internalToken);
        return seckillService.useUserCoupon(userCouponId, userId, orderNo, amount);
    }

    /** 内部接口：撤销核销（下单失败补偿） */
    @PostMapping("/internal/user-coupon/release")
    public Map<String, Object> releaseUserCoupon(
            @RequestParam("userCouponId") Long userCouponId,
            @RequestParam("orderNo") String orderNo,
            @RequestHeader(value = "X-Internal-Token", required = false) String internalToken) {
        requireInternal(internalToken);
        return seckillService.releaseUserCoupon(userCouponId, orderNo);
    }

    /** 内部密钥校验：不匹配一律当内部调用失败 */
    private void requireInternal(String token) {
        if (!secretKey.equals(token)) {
            log.warn("【内部接口】密钥不匹配的调用被拒绝 token={}", token);
            throw new SeckillException(403, "内部接口不允许外部调用");
        }
    }

    // ==================================================================
    // 管理端：券配置增删改查
    //
    // 路径都用 /coupon 前缀。注意 POST /seckill/{couponId} 是抢券，
    // 和 POST /seckill/coupon 共存时，Spring 会优先匹配字面量 /coupon，
    // 不会尝试把 "coupon" 解析成 Long。
    // ==================================================================

    @GetMapping("/coupon/list")
    public Map<String, Object> listCoupons(
            @RequestParam(value = "page", defaultValue = "1") Integer page,
            @RequestParam(value = "size", defaultValue = "10") Integer size,
            @RequestParam(value = "keyword", required = false) String keyword) {
        return seckillService.pageCoupons(keyword, page, size);
    }

    @PostMapping("/coupon")
    public Map<String, Object> createCoupon(@RequestBody CouponForm form) {
        return seckillService.createCoupon(form);
    }

    @PutMapping("/coupon/{id}")
    public Map<String, Object> updateCoupon(@PathVariable("id") Long id,
                                            @RequestBody CouponForm form) {
        return seckillService.updateCoupon(id, form);
    }

    @DeleteMapping("/coupon/{id}")
    public Map<String, Object> deleteCoupon(@PathVariable("id") Long id) {
        seckillService.deleteCoupon(id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("success", true);
        result.put("message", "优惠券已删除 id=" + id);
        return result;
    }
}
