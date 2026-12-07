package com.hjj.petwash.inventory.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 库存 Mapper（单行改分桶）。
 *
 * ## 为什么不再用 stock 单表
 * 压测时 30 并发全部打在 dish_id=1 这一行上，Seata 的全局锁 lockKey 是「表:主键」，
 * 也就是 `stock:1` —— 全系统只有 1 把锁，谁都得排队。
 * 日志里就是：
 *   LockConflictException: get global lock fail, lockKeys:stock:1
 *
 * ## 分桶为什么能解决
 * 把一行拆成 10 行（bucket_no 0~9），lockKey 变成
 * `stock_bucket:1`、`stock_bucket:2`…… 一共 10 把不同的锁。
 * 并发请求随机落桶，理想情况下 10 个事务可以真正并行，
 * 只有落进同一个桶才会竞争。
 *
 * ## 扣减仍然用带条件的 UPDATE
 * 影响行数为 0 就代表这个桶不够扣，调用方换下一个桶重试。
 * 绝不能用「先查后改」，那是并发下超卖的经典来源。
 */
@Mapper
public interface StockMapper {

    /**
     * 从指定桶里扣减。
     * 返回 0 表示「这个桶余量不足」，不代表商品没库存 —— 调用方要继续换桶。
     */
    @Update("UPDATE stock_bucket SET quantity = quantity - #{count} " +
            "WHERE dish_id = #{dishId} AND bucket_no = #{bucketNo} AND quantity >= #{count}")
    int deductBucket(@Param("dishId") Long dishId,
                     @Param("bucketNo") int bucketNo,
                     @Param("count") Integer count);

    /** 所有桶余量之和，即这个商品的实际可售库存 */
    @Select("SELECT COALESCE(SUM(quantity), 0) FROM stock_bucket WHERE dish_id = #{dishId}")
    int sumQuantity(@Param("dishId") Long dishId);

    /**
     * 单个桶的最大余量。
     *
     * 用来区分两种「扣减失败」，它们的处理方式完全不同：
     *   - max &lt; count 但 SUM &gt;= count：库存碎片化，单次买不了这么多，
     *     但拆成两次能买 —— 提示用户「单次最多 N 件」比说「已售罄」准确
     *   - SUM &lt; count：真的没货了
     * 不做这个区分的话，用户会看到「还有 8 件库存却提示已售罄」，
     * 这在大额订单上几乎必然复现。
     */
    @Select("SELECT COALESCE(MAX(quantity), 0) FROM stock_bucket WHERE dish_id = #{dishId}")
    int maxBucketQuantity(@Param("dishId") Long dishId);

    /** Select the lowest-stock bucket before updating it; Seata AT cannot parse UPDATE subqueries. */
    @Select("SELECT bucket_no FROM stock_bucket WHERE dish_id = #{dishId} " +
            "ORDER BY quantity ASC, bucket_no ASC LIMIT 1")
    Integer selectRestoreBucket(@Param("dishId") Long dishId);

    @Update("UPDATE stock_bucket SET quantity = quantity + #{count} " +
            "WHERE dish_id = #{dishId} AND bucket_no = #{bucketNo}")
    int restoreBucket(@Param("dishId") Long dishId,
                      @Param("bucketNo") Integer bucketNo,
                      @Param("count") Integer count);

    /**
     * 补货：把 count 件均分到各桶。
     *
     * ## 为什么均分而不是全加到 0 号桶
     * 全加到 0 号桶的话，扣减时「随机起点 + 环形遍历」会先摸这个桶，
     * 一个桶承担几乎全部并发写，分桶就白分了。均分能让并发压力回到各个桶上。
     *
     * ## 两条语句怎么配合（这里原来有个丢数据的 bug）
     * count = q * bucketCount + r，其中 q = count DIV bucketCount，r = count MOD bucketCount。
     *   - 桶号 < r 的那 r 个桶：各加 q + 1 件
     *   - 剩下的桶：各加 q 件
     * 两条加起来正好 q * bucketCount + r = count。
     *
     * 原实现两条语句都只加 q，**没有给前 r 个桶补那 1 件**，余数被直接丢掉：
     * 例如 10 个桶补 5 件（q=0, r=5），两条语句都是 +0，实际一件都没加进去，
     * 接口却返回「补货成功 5 件」，库存对账时才发现少。
     */
    @Update("UPDATE stock_bucket SET quantity = quantity + (#{count} DIV #{bucketCount}) + 1 " +
            "WHERE dish_id = #{dishId} AND bucket_no < (#{count} MOD #{bucketCount})")
    int replenishSmallRemainder(@Param("dishId") Long dishId,
                                @Param("count") Integer count,
                                @Param("bucketCount") int bucketCount);

    @Update("UPDATE stock_bucket SET quantity = quantity + (#{count} DIV #{bucketCount}) " +
            "WHERE dish_id = #{dishId} AND bucket_no >= (#{count} MOD #{bucketCount})")
    int replenishMainPart(@Param("dishId") Long dishId,
                          @Param("count") Integer count,
                          @Param("bucketCount") int bucketCount);

    /** 某个服务项目已经建了几个桶（没建过就是 0） */
    @Select("SELECT COUNT(*) FROM stock_bucket WHERE dish_id = #{dishId}")
    int bucketCount(@Param("dishId") Long dishId);

    /**
     * 新建服务项目时初始化库存桶。
     *
     * 没有这一步的话，新项目库存为 0，扣减会一直失败，
     * 而且页面上「剩余 0 件」用户看了也不敢下单。
     */
    @Insert("INSERT INTO stock_bucket(dish_id, bucket_no, quantity) VALUES (#{dishId}, #{bucketNo}, #{count})")
    int insertBucket(@Param("dishId") Long dishId,
                     @Param("bucketNo") int bucketNo,
                     @Param("count") int count);
}
