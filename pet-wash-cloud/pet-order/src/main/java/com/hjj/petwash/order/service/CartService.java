package com.hjj.petwash.order.service;

import com.hjj.petwash.order.client.CatalogClient;
import com.hjj.petwash.order.entity.Cart;
import com.hjj.petwash.order.exception.BusinessException;
import com.hjj.petwash.order.mapper.CartMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 购物车。
 *
 * 两个刻意的取舍：
 *
 * ① 不存商品名和价格，展示时实时查 catalog。
 *    冗余价格的话，商品调价后购物车还显示旧价，结算按新价，
 *    用户会觉得被坑。购物车是「还没买」，价格应该跟着商品走。
 *
 * ② 加购用 ON DUPLICATE KEY，不做「先查后插」。
 *    后者在并发下会插出两行重复商品。
 */
@Slf4j
@Service
public class CartService {

    /** 单个商品一次最多买这么多，防手滑和恶意刷单 */
    private static final int MAX_QUANTITY_PER_ITEM = 99;

    /** 购物车最多放这么多种商品 */
    private static final int MAX_ITEMS = 50;

    @Resource
    private CartMapper cartMapper;

    @Resource
    private CatalogClient catalogClient;

    /**
     * 加购。
     *
     * 先确认商品真实存在且在售 —— 否则购物车里能塞进任意 dishId，
     * 结算时才报错，体验很差。
     */
    @Transactional(rollbackFor = Exception.class)
    public Cart add(Long userId, Long dishId, Integer quantity) {
        int qty = (quantity == null || quantity < 1) ? 1 : quantity;
        if (qty > MAX_QUANTITY_PER_ITEM) {
            throw new BusinessException(400, "单个商品最多购买 " + MAX_QUANTITY_PER_ITEM + " 件");
        }

        Map<String, Object> dish = fetchDish(dishId);
        if (dish == null) {
            throw new BusinessException(404, "商品不存在");
        }
        Object status = dish.get("status");
        if (status != null && !"ON_SALE".equals(String.valueOf(status))) {
            throw new BusinessException(400, "商品已下架");
        }

        Cart exist = cartMapper.selectByUserAndDish(userId, dishId);
        if (exist == null && cartMapper.countByUser(userId) >= MAX_ITEMS) {
            throw new BusinessException(400, "购物车最多放 " + MAX_ITEMS + " 种商品");
        }
        if (exist != null && exist.getQuantity() + qty > MAX_QUANTITY_PER_ITEM) {
            throw new BusinessException(400, "单个商品最多购买 " + MAX_QUANTITY_PER_ITEM + " 件");
        }

        cartMapper.addOrIncrement(userId, dishId, qty);
        log.info("【购物车】加购 userId={} dishId={} qty={}", userId, dishId, qty);
        return cartMapper.selectByUserAndDish(userId, dishId);
    }

    /**
     * 列表：购物车条目 + 实时商品信息 + 勾选合计。
     *
     * 商品被删或下架时标记 invalid=true，前端灰显，
     * 不静默丢掉 —— 用户会以为自己的东西被系统吃掉了。
     */
    public Map<String, Object> list(Long userId) {
        List<Cart> rows = cartMapper.selectByUser(userId);
        List<Map<String, Object>> items = new ArrayList<>(rows.size());

        int checkedCount = 0;
        int totalQuantity = 0;
        BigDecimal checkedAmount = BigDecimal.ZERO;

        for (Cart c : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", c.getId());
            item.put("dishId", c.getDishId());
            item.put("quantity", c.getQuantity());
            item.put("checked", c.getChecked());

            Map<String, Object> dish = fetchDish(c.getDishId());
            BigDecimal price = BigDecimal.ZERO;

            if (dish == null) {
                item.put("invalid", true);
                item.put("name", "商品已失效");
                item.put("price", BigDecimal.ZERO);
                item.put("image", null);
                item.put("subtotal", BigDecimal.ZERO);
            } else {
                price = toDecimal(dish.get("price"));
                Object name = dish.get("name");
                item.put("invalid", false);
                item.put("name", name == null ? "商品" + c.getDishId() : name);
                item.put("subtitle", dish.get("subtitle"));
                item.put("spec", dish.get("spec"));
                // 前端按 category 渲染对应的商品视觉，缺了就只能显示默认色
                item.put("category", dish.get("category"));
                item.put("price", price);
                item.put("image", dish.get("image"));
                item.put("subtotal", price.multiply(BigDecimal.valueOf(c.getQuantity())));
            }
            items.add(item);

            totalQuantity += c.getQuantity();
            if (c.getChecked() != null && c.getChecked() == 1 && !Boolean.TRUE.equals(item.get("invalid"))) {
                checkedCount += c.getQuantity();
                checkedAmount = checkedAmount.add(price.multiply(BigDecimal.valueOf(c.getQuantity())));
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("itemCount", items.size());
        result.put("totalQuantity", totalQuantity);
        result.put("checkedCount", checkedCount);
        result.put("checkedAmount", checkedAmount);
        return result;
    }

    public void updateQuantity(Long userId, Long id, Integer quantity) {
        if (quantity == null || quantity < 1) {
            throw new BusinessException(400, "数量至少为 1");
        }
        if (quantity > MAX_QUANTITY_PER_ITEM) {
            throw new BusinessException(400, "单个商品最多购买 " + MAX_QUANTITY_PER_ITEM + " 件");
        }
        requireOwned(id, userId);
        cartMapper.updateQuantity(id, userId, quantity);
    }

    public void updateChecked(Long userId, Long id, Integer checked) {
        requireOwned(id, userId);
        cartMapper.updateChecked(id, userId, checked != null && checked == 1 ? 1 : 0);
    }

    public void checkAll(Long userId, Integer checked) {
        cartMapper.updateAllChecked(userId, checked != null && checked == 1 ? 1 : 0);
    }

    public void delete(Long userId, Long id) {
        requireOwned(id, userId);
        cartMapper.delete(id, userId);
        log.info("【购物车】删除 userId={} id={}", userId, id);
    }

    /** 下单成功后按商品清掉购物车项 */
    public void removeByDish(Long userId, Long dishId) {
        cartMapper.deleteByDish(userId, dishId);
    }

    private Cart requireOwned(Long id, Long userId) {
        Cart c = cartMapper.selectByIdAndUser(id, userId);
        if (c == null) {
            throw new BusinessException(404, "购物车条目不存在");
        }
        return c;
    }

    /**
     * 查商品信息。
     *
     * 捕获异常返回 null 而不是往上抛：catalog 挂掉时，
     * 购物车应该还能打开（显示「商品已失效」），而不是整页 500。
     */
    private Map<String, Object> fetchDish(Long dishId) {
        try {
            return catalogClient.getDish(dishId);
        } catch (Exception e) {
            log.warn("【购物车】查询商品失败 dishId={} err={}", dishId, e.getMessage());
            return null;
        }
    }

    private BigDecimal toDecimal(Object v) {
        if (v == null) {
            return BigDecimal.ZERO;
        }
        if (v instanceof BigDecimal) {
            return (BigDecimal) v;
        }
        if (v instanceof Number) {
            return BigDecimal.valueOf(((Number) v).doubleValue());
        }
        try {
            return new BigDecimal(String.valueOf(v));
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }
}
