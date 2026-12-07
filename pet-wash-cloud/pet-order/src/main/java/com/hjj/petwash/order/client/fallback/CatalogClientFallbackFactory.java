package com.hjj.petwash.order.client.fallback;

import com.hjj.petwash.order.client.CatalogClient;
import com.hjj.petwash.order.exception.BusinessException;
import feign.FeignException;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

/**
 * pet-catalog 调用失败时的降级实现。
 *
 * ## 404 必须原样抛出
 *   loadDish() 里靠 catch FeignException 判断 status==404 来给出
 *   「服务项目不存在」的提示。如果这里把 404 也降级成 503，
 *   用户下单一个不存在的项目时，看到的会是「系统繁忙」——
 *   排查时会被这个提示带到完全错误的方向。
 *
 * ## 其余情况统一 503
 *   超时、连接拒绝、5xx、熔断打开，对调用方来说都是「拿不到价格」，
 *   拿不到价格就不能下单（不能猜价格），所以直接终止并让 Seata 回滚。
 */
@Component
public class CatalogClientFallbackFactory implements FallbackFactory<CatalogClient> {

    @Override
    public CatalogClient create(Throwable cause) {
        return id -> {
            if (cause instanceof FeignException fe && fe.status() == 404) {
                throw fe;
            }
            throw new BusinessException(503, "服务项目信息暂时不可用，请稍后重试");
        };
    }
}
