package com.hjj.petwash.order.client.fallback;

import com.hjj.petwash.order.client.InventoryClient;
import com.hjj.petwash.order.exception.BusinessException;
import feign.FeignException;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * pet-inventory 调用失败时的降级实现。
 *
 * ## 为什么两个方法都直接抛 503，而不是返回 success=false
 *   deduct 正常失败时会返回 {success:false, code:409, message:"已售罄"}，
 *   那是「库存真的不够」的业务结论。如果降级也返回 success=false，
 *   上层就无法区分「没货」和「库存服务挂了」：
 *   前者应该告诉用户换个时间，后者应该让用户稍后重试。
 *
 *   而且库存扣不动时下单必须中止，抛异常和返回 false 都会滚事务，
 *   但抛 503 能保证前端拿到正确的状态码。
 *
 * ## restore 用在关单/退款的补偿链路里
 *   补偿时如果库存服务不可用，宁可让本次操作失败（抛 503）
 *   也不能假装成功——假装成功会留下「订单关了但名额没退回」的脏数据。
 */
@Component
public class InventoryClientFallbackFactory implements FallbackFactory<InventoryClient> {

    @Override
    public InventoryClient create(Throwable cause) {
        return new InventoryClient() {

            @Override
            public Map<String, Object> deduct(Long dishId, Integer count) {
                if (cause instanceof FeignException fe && fe.status() >= 400 && fe.status() < 500) {
                    throw fe;
                }
                throw new BusinessException(503, "库存服务暂时不可用，请稍后重试");
            }

            @Override
            public Map<String, Object> restore(Long dishId, Integer count) {
                if (cause instanceof FeignException fe && fe.status() >= 400 && fe.status() < 500) {
                    throw fe;
                }
                throw new BusinessException(503, "库存服务暂时不可用，订单操作未完成");
            }
        };
    }
}
