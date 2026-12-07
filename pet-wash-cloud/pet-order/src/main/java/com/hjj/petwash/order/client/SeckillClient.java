package com.hjj.petwash.order.client;

import com.hjj.petwash.order.client.fallback.SeckillClientFallbackFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 秒杀 / 优惠券服务 Feign 客户端。
 *
 * 为什么券的核销由 order 侧调用，而不是让前端先核销再下单：
 *   前端「先核销、再下单」中间任何一步失败，都会出现「券没了、单也没生成」。
 *   放在下单流程内部，失败时可以就地补偿（release）。
 *
 * Feign 传播订单的 XID，券核销和释放加入订单的全局事务。
 *
 * 这两个接口走 /internal/ 前缀，seckill 侧会校验 X-Internal-Token：
 * 它们不过网关，拿不到 X-User-Id，而核销比查询危险得多，
 * 不能只靠普通登录态就放行。
 */
@FeignClient(name = "pet-seckill", fallbackFactory = SeckillClientFallbackFactory.class)
public interface SeckillClient {

    /**
     * 核销一张用户券。
     *
     * 同一 userCouponId + orderNo 重复调用是幂等的（服务端会认成同一次核销），
     * 所以网络超时后重试是安全的。
     */
    @PostMapping("/seckill/internal/user-coupon/use")
    Map<String, Object> useCoupon(@RequestHeader("X-Internal-Token") String internalToken,
                                  @RequestParam("userCouponId") Long userCouponId,
                                  @RequestParam("userId") Long userId,
                                  @RequestParam("orderNo") String orderNo,
                                  @RequestParam("amount") BigDecimal amount);

    /** 撤销核销（下单失败补偿）。只撤 orderNo 匹配的那条，不会误放别人的券 */
    @PostMapping("/seckill/internal/user-coupon/release")
    Map<String, Object> releaseCoupon(@RequestHeader("X-Internal-Token") String internalToken,
                                      @RequestParam("userCouponId") Long userCouponId,
                                      @RequestParam("orderNo") String orderNo);
}

