package com.hjj.petwash.order.client.fallback;

import com.hjj.petwash.order.client.UserClient;
import com.hjj.petwash.order.dto.UserDTO;
import com.hjj.petwash.order.exception.BusinessException;
import feign.FeignException;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.stereotype.Component;

/**
 * pet-user 调用失败时的降级实现。
 *
 * ## 为什么用 FallbackFactory 而不是 fallback
 *   fallback 只能拿到「已经降级后的返回值」，不知道到底为什么失败；
 *   FallbackFactory 的 create(Throwable cause) 能拿到原始异常，
 *   才能区分「用户不存在」和「用户服务挂了」——这两件事的对外语义完全不同。
 *
 * ## 为什么 4xx 要原样抛回去
 *   403/404 是业务结论，不是服务故障。把它一并降级成「服务不可用」，
 *   等于告诉用户「系统坏了」，而真实原因是「这个用户不存在」。
 *   所以 4xx 原样抛出，交给上层已有的业务分支处理。
 *
 * ## 为什么降级要抛异常而不是返回 null
 *   getById 返回 null 时，OrderService 会走到「用户不存在，无法下单」分支，
 *   把技术故障伪装成业务结论。这里抛 503，前端能正确提示「稍后重试」，
 *   而不是让用户以为自己账号没了。
 */
@Component
public class UserClientFallbackFactory implements FallbackFactory<UserClient> {

    @Override
    public UserClient create(Throwable cause) {
        return id -> {
            if (cause instanceof FeignException fe && fe.status() >= 400 && fe.status() < 500) {
                throw fe;
            }
            throw new BusinessException(503, "用户服务暂时不可用，请稍后重试");
        };
    }
}
