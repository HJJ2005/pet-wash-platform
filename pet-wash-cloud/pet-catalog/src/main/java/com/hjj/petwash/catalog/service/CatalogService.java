package com.hjj.petwash.catalog.service;

import com.hjj.petwash.catalog.cache.CacheService;
import com.hjj.petwash.catalog.dto.DishForm;
import com.hjj.petwash.catalog.entity.Dish;
import com.hjj.petwash.catalog.exception.BusinessException;
import com.hjj.petwash.catalog.mapper.DishMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.annotation.Resource;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 服务项目的读写。
 *
 * 读路径（getById）走缓存；写路径（新增/修改/删除）必须让缓存失效，
 * 否则会出现「改了价格，详情页还是旧价」——这是缓存最典型的坑。
 *
 * 为什么列表不缓存：
 *   列表的失效条件是「任意一条数据变更」，等于每次写都要清一大片 key，
 *   命中率低还得维护分页维度，收益不抵复杂度。单条详情才是 cache-aside 的甜点。
 */
@Slf4j
@Service
public class CatalogService {

    /** 缓存基础 TTL（秒）。实际会加 0~60 秒随机抖动 */
    private static final long DISH_TTL_SECONDS = 300;

    private static final int NAME_MAX = 64;
    private static final int PAGE_SIZE_MAX = 100;
    private static final int DURATION_MAX = 1440;
    private static final BigDecimal PRICE_MAX = new BigDecimal("999999.99");

    /** 只有这两个状态，避免脏值进库 */
    private static final List<String> VALID_STATUS = Arrays.asList("ON_SALE", "OFF_SHELF");

    private static final String CACHE_PREFIX = "catalog:dish:";

    @Resource
    private DishMapper dishMapper;

    @Resource
    private CacheService cacheService;

    // ------------------------------------------------------------------
    // 读
    // ------------------------------------------------------------------

    /**
     * @return 不存在时返回 null（调用方决定返回 404 还是空对象）
     */
    public Map<String, Object> getById(Long id) {
        String key = CACHE_PREFIX + id;

        Dish dish = cacheService.get(key, Dish.class, () -> {
            log.info("【查库】SELECT dish WHERE id={}", id);
            return dishMapper.selectById(id);
        }, DISH_TTL_SECONDS);

        return dish == null ? null : toMap(dish);
    }

    /**
     * 分页列表 + 名称模糊搜索。走数据库，不缓存（原因见类注释）。
     */
    public Map<String, Object> page(String keyword, Integer page, Integer size) {
        int p = (page == null || page < 1) ? 1 : page;
        int s = (size == null || size < 1 || size > PAGE_SIZE_MAX) ? 10 : size;
        String kw = StringUtils.hasText(keyword) ? keyword.trim() : null;

        long total = dishMapper.countByKeyword(kw);
        List<Dish> rows = dishMapper.selectList(kw, (p - 1) * s, s);

        List<Map<String, Object>> records = new ArrayList<>(rows.size());
        for (Dish dish : rows) {
            records.add(toMap(dish));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("page", p);
        result.put("size", s);
        result.put("records", records);
        return result;
    }

    // ------------------------------------------------------------------
    // 写
    // ------------------------------------------------------------------

    public Map<String, Object> create(DishForm form) {
        validate(form, true);

        Dish dish = new Dish();
        dish.setName(form.getName().trim());
        dish.setSubtitle(trimToNull(form.getSubtitle()));
        dish.setPrice(form.getPrice());
        dish.setDurationMinutes(form.getDurationMinutes());
        dish.setSuitFor(trimToNull(form.getSuitFor()));
        dish.setIncludes(trimToNull(form.getIncludes()));
        dish.setNotice(trimToNull(form.getNotice()));
        dish.setDescription(trimToNull(form.getDescription()));
        dish.setStatus(StringUtils.hasText(form.getStatus()) ? form.getStatus().trim() : "ON_SALE");

        dishMapper.insert(dish);

        // 这个 id 之前可能被查过，缓存里留着「空值占位」（防穿透机制缓存 __NULL__ 60~90 秒），
        // 不清掉的话新项目在缓存过期前一直查不到。
        cacheService.evict(CACHE_PREFIX + dish.getId());

        log.info("新增服务项目 id={} name={} price={}", dish.getId(), dish.getName(), dish.getPrice());
        return toMap(dish);
    }

    public Map<String, Object> update(Long id, DishForm form) {
        Dish existing = dishMapper.selectById(id);
        if (existing == null) {
            throw new BusinessException(404, "服务项目不存在 id=" + id);
        }
        validate(form, false);

        Dish patch = new Dish();
        patch.setId(id);
        patch.setName(StringUtils.hasText(form.getName()) ? form.getName().trim() : null);
        patch.setSubtitle(trimToNull(form.getSubtitle()));
        patch.setPrice(form.getPrice());
        patch.setDurationMinutes(form.getDurationMinutes());
        patch.setSuitFor(trimToNull(form.getSuitFor()));
        patch.setIncludes(trimToNull(form.getIncludes()));
        patch.setNotice(trimToNull(form.getNotice()));
        patch.setDescription(trimToNull(form.getDescription()));
        patch.setStatus(StringUtils.hasText(form.getStatus()) ? form.getStatus().trim() : null);

        if (patch.getName() == null && patch.getSubtitle() == null && patch.getPrice() == null
                && patch.getDurationMinutes() == null && patch.getSuitFor() == null
                && patch.getIncludes() == null && patch.getNotice() == null
                && patch.getDescription() == null && patch.getStatus() == null) {
            throw new BusinessException(400, "没有需要修改的字段");
        }

        dishMapper.update(patch);
        cacheService.evict(CACHE_PREFIX + id);

        log.info("修改服务项目 id={}", id);
        return toMap(dishMapper.selectById(id));
    }

    /**
     * 删除服务项目。
     *
     * 物理删除。历史订单里存的是 dish_id，删掉后订单详情会查不到项目名 ——
     * 真实业务应改成「下架」（status=OFF_SHELF）而不是删除。
     * 这里保留删除能力是为了 CRUD 完整，但推荐用 PUT 改状态下架。
     */
    public void delete(Long id) {
        Dish existing = dishMapper.selectById(id);
        if (existing == null) {
            throw new BusinessException(404, "服务项目不存在 id=" + id);
        }
        dishMapper.deleteById(id);
        cacheService.evict(CACHE_PREFIX + id);
        log.info("删除服务项目 id={} name={}", id, existing.getName());
    }

    /** 数据变更后调用，让缓存立即失效 */
    public void evict(Long id) {
        cacheService.evict(CACHE_PREFIX + id);
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    /**
     * @param creating true 表示新增（名称/价格/时长必填）；false 表示修改（可空）
     */
    private void validate(DishForm form, boolean creating) {
        if (form == null) {
            throw new BusinessException(400, "请求体不能为空");
        }

        if (creating && !StringUtils.hasText(form.getName())) {
            throw new BusinessException(400, "项目名称不能为空");
        }
        if (StringUtils.hasText(form.getName()) && form.getName().trim().length() > NAME_MAX) {
            throw new BusinessException(400, "项目名称不能超过 " + NAME_MAX + " 个字符");
        }

        if (creating && form.getPrice() == null) {
            throw new BusinessException(400, "价格不能为空");
        }
        if (form.getPrice() != null) {
            if (form.getPrice().compareTo(BigDecimal.ZERO) <= 0) {
                throw new BusinessException(400, "价格必须大于 0");
            }
            if (form.getPrice().compareTo(PRICE_MAX) > 0) {
                throw new BusinessException(400, "价格不能超过 " + PRICE_MAX);
            }
        }

        if (creating && form.getDurationMinutes() == null) {
            throw new BusinessException(400, "服务时长不能为空");
        }
        if (form.getDurationMinutes() != null) {
            int d = form.getDurationMinutes();
            if (d < 1 || d > DURATION_MAX) {
                throw new BusinessException(400, "服务时长需在 1~" + DURATION_MAX + " 分钟之间");
            }
        }

        if (StringUtils.hasText(form.getStatus())
                && !VALID_STATUS.contains(form.getStatus().trim())) {
            throw new BusinessException(400, "状态只能是 ON_SALE 或 OFF_SHELF");
        }

        // 详情字段只做长度兜底：这些是文案，不做语义校验，
        // 但要防止有人把几百万字的文章塞进来撑爆详情页。
        checkLen(form.getSubtitle(), 128, "副标题");
        checkLen(form.getSuitFor(), 128, "适用宠物");
        checkLen(form.getIncludes(), 600, "服务包含");
        checkLen(form.getNotice(), 600, "预约须知");
        checkLen(form.getDescription(), 2000, "详细介绍");
    }

    private void checkLen(String value, int max, String field) {
        if (value != null && value.trim().length() > max) {
            throw new BusinessException(400, field + "不能超过 " + max + " 个字符");
        }
    }

    private String trimToNull(String value) {
        if (!StringUtils.hasText(value)) {
            return null;
        }
        return value.trim();
    }

    private Map<String, Object> toMap(Dish dish) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", dish.getId());
        result.put("name", dish.getName());
        result.put("subtitle", dish.getSubtitle());
        result.put("category", dish.getCategory());
        result.put("price", dish.getPrice());
        result.put("spec", dish.getSpec());
        result.put("stockShow", dish.getStockShow());
        result.put("durationMinutes", dish.getDurationMinutes());
        result.put("suitFor", dish.getSuitFor());
        result.put("includes", dish.getIncludes());
        result.put("notice", dish.getNotice());
        result.put("description", dish.getDescription());
        result.put("status", dish.getStatus());
        return result;
    }
}
