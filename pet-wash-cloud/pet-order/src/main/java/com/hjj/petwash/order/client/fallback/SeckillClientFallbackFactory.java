package com.hjj.petwash.order.client.fallback;

import com.hjj.petwash.order.client.SeckillClient;
import com.hjj.petwash.order.exception.BusinessException;
import feign.FeignException;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Map;

/**
 * pet-seckill 调用失败时的降级实现。
 *
 * ## 4xx 原样抛出
 *   券已被使用、券已过期这类结论由 seckill 用 4xx + message 返回，
 *   上层 useCouponOrFail() 会把它翻译成用户看得懂的提示。
 *   这里如果拦下来改成 503，用户会以为系统故障，实际是自己券的问题。
 *
 * ## release 的降级尤其要谨慎
 *   撤销核销发生在「下单失败要补偿」的路径上。降级返回成功，
 *   等于券被扣了却没还回去，用户会凭空少一张券。
 *   所以宁可抛 503 让本次补偿显式失败、留下日志，也不能假装成功。
 */
@Component
public class SeckillClientFallbackFactory implements FallbackFactory<SeckillClient> {

    @Override
    public SeckillClient create(Throwable cause) {
        return new SeckillClient() {

            @Override
            public Map<String, Object> useCoupon(String internalToken, Long userCouponId, Long userId,
                                                 String orderNo, BigDecimal amount) {
                if (cause instanceof FeignException fe && fe.status() >= 400 && fe.status() < 500) {
                    throw fe;
                }
                throw new BusinessException(503, "优惠券服务暂时不可用，请稍后重试");
            }

            @Override
            public Map<String, Object> releaseCoupon(String internalToken, Long userCouponId, String orderNo) {
                if (cause instanceof FeignException fe && fe.status() >= 400 && fe.status() < 500) {
                    throw fe;
                }
                throw new BusinessException(503, "优惠券服务暂时不可用，退还优惠券失败");
            }
        };
    }
}
