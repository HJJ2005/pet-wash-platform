package com.hjj.petwash.order.service;

import com.hjj.petwash.order.client.CatalogClient;
import com.hjj.petwash.order.dto.BookingDTO;
import com.hjj.petwash.order.client.InventoryClient;
import com.hjj.petwash.order.client.SeckillClient;
import com.hjj.petwash.order.client.UserClient;
import com.hjj.petwash.order.dto.OrderMessage;
import com.hjj.petwash.order.dto.UserDTO;
import com.hjj.petwash.order.entity.OrderEntity;
import com.hjj.petwash.order.exception.BusinessException;
import com.hjj.petwash.order.mapper.OrderDetailMapper;
import com.hjj.petwash.order.mapper.OrderMapper;
import com.hjj.petwash.order.mq.OrderMessageProducer;
import feign.FeignException;
import io.seata.spring.annotation.GlobalTransactional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import javax.annotation.Resource;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 下单业务编排 —— 核心，加固。
 *
 * ## 为什么两个注解都标在同一个方法上
 *   @GlobalTransactional（Seata，最外层）→ 向 TC 申请 XID，管跨库跨服务
 *   @Transactional（Spring，内层）      → 管本方法内的本地事务
 *
 * 少写 @Transactional 会怎样：orders 和 order_detail 两条 INSERT 各自自动提交，
 * 在 Seata 眼里就是**两个独立分支**（实测日志里出现过 branchId 357、358 两个
 * resourceId=pet_order 的分支）。语义上「订单主表 + 明细」本来是同一个不可拆单元，
 * 拆成两个分支既多一次 TC 通信，也让回滚粒度变粗。加上之后合并成一个分支。
 *
 * ## 失败为什么一律 throw 而不是 return
 *   return 一个 success=false 的 Map，全局事务会照常 commit。
 *   当前链路只有「扣库存」一个远程分支，看起来没事；
 *   但只要以后在它前面加了「扣优惠券」「加积分」，库存不足时 return，
 *   前面那些分支就永久生效了——这才是分布式事务最常见的漏回滚。
 *   所以：**可预期失败也要抛异常，让全局事务回滚，再由上层翻译成人话。**
 */
@Slf4j
@Service
public class OrderService {

    /**
     * 价格不再硬编码。
     *
     * 原来这里写着 UNIT_PRICE = 128，只适合「只有一个服务项目」的骨架阶段。
     * 项目扩充到 10 个不同价位后，买 38 元的局部清洁也会扣 128 ——
     * 这属于资金错误，必须改成按 dishId 实时查 catalog 服务。
     */

    /**
     * 单次下单数量上限。
     *
     * 为什么是 100：单次下单 100 件以上不符合正常消费场景，超出大概率是脚本或参数异常。
     * 没有这个上限时，库存充足（99xxx 件）就能生成 128 × 1000000 = 1.28 亿的订单。
     */
    private static final int MAX_COUNT = 100;

    /**
     * requestId 最大长度。
     *
     * 订单号 = "PW" + requestId，orders.number 是 varchar(50)。
     * 理论上限是 48，这里取 32 —— 给前缀和以后改格式留余量，
     * 同时不给调用方留「刚刚好卡在边界」的机会。
     */
    private static final int MAX_REQUEST_ID_LEN = 32;

    /**
     * requestId 允许的字符：字母、数字、下划线、中划线。
     *
     * 为什么限制：订单号会进日志、进 URL、进 SQL 的 LIKE 查询。
     * 不加限制的话，含 % 或空格的 requestId 会让排查和对账变得很难受。
     */
    private static final Pattern REQUEST_ID_PATTERN = Pattern.compile("^[A-Za-z0-9_-]+$");

    @Resource
    private UserClient userClient;

    @Resource
    private InventoryClient inventoryClient;

    @Resource
    private CatalogClient catalogClient;

    @Resource
    private SeckillClient seckillClient;

    /**
     * 调 seckill 内部接口用的密钥，必须与 seckill 侧配置一致。
     *
     * 这是券核销链路的第二道防线：这些接口不过网关，
     * 没有 X-User-Id，只能靠共享密钥确认「确实是 order 服务在调」。
     */
    @Value("${pet.order.internal-token:pet-wash-internal}")
    private String internalToken;

    @Resource
    private OrderMapper orderMapper;

    @Resource
    private OrderDetailMapper orderDetailMapper;

    @Resource
    private OrderMessageProducer orderMessageProducer;

    /**
     * 下单后多久触发「超时未支付自动关单」的检查（秒）。
     *
     * 默认 1800 秒 = 30 分钟，和计划要求一致。
     * 测试时用启动参数覆盖：--pet.order.close-delay-seconds=20，
     * 否则要等半小时才能看到效果。
     */
    @Value("${pet.order.close-delay-seconds:1800}")
    private long closeDelaySeconds;

    @Value("${pet.order.appointment-slot-capacity:3}")
    private int appointmentSlotCapacity;

    /** 订单状态：与 orders.status 字段保持一致，语义为宠物门店服务履约 */
    private static final int STATUS_PENDING_PAY = 1;   // 待付款
    private static final int STATUS_PAID = 2;          // 已付款，待服务
    private static final int STATUS_SHIPPED = 3;       // 服务中
    private static final int STATUS_DELIVERING = 4;    // 待客户确认
    private static final int STATUS_COMPLETED = 5;     // 服务已完成
    private static final int STATUS_CANCELLED = 6;     // 已取消
    private static final int STATUS_REFUNDED = 7;      // 已退款

    /**
     * @param requestId    幂等键。调用方重复点击时传同一个值，只会成功一次；
     *                     不传则退化成时间戳，失去幂等能力（仅演示用）
     * @param userCouponId 使用的用户券 id（user_coupon.id）。不传表示不用券。
     *                     券的核销随订单全局事务提交或回滚。
     * @param fail         传 true 时在扣完库存、写完订单后主动抛异常，验证全局回滚。
     *                     该参数受 pet.order.mock-fail-enabled 开关控制，生产环境关闭
     */
    @GlobalTransactional(name = "create-order", rollbackFor = Exception.class)
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public Map<String, Object> createOrder(Long userId, Long dishId, Integer count,
                                           String requestId, Long userCouponId,
                                           BookingDTO booking, boolean fail) {

        // ① 参数校验放最前面：不碰远程、不碰数据库，失败了没有任何东西需要回滚。
        //    count <= 0 必须拦住 —— 库存扣减 SQL 是 quantity = quantity - #{count}，
        //    传 -100 会让库存凭空多 100，而且 WHERE quantity >= -100 恒成立，一条都拦不住。
        if (userId == null || dishId == null) {
            throw new BusinessException(400, "userId / dishId 不能为空");
        }
        if (count == null || count <= 0) {
            throw new BusinessException(400, "下单数量必须大于 0");
        }
        // count 上限：库存充足时可以生成任意大的订单（128 × 1000000 = 1.28 亿），
        // 单次下单超过 100 件不符合正常消费场景，直接判为异常请求。
        if (count > MAX_COUNT) {
            throw new BusinessException(400, "单次最多购买 " + MAX_COUNT + " 件");
        }
        // requestId 校验：订单号 = "PW" + requestId，而 orders.number 是 varchar(50)。
        // 不校验长度的话，传 60 个字符就撞数据库截断 -> DataIntegrityViolationException
        // -> 500，而且是在扣完库存之后才炸，白耗一次全局事务。
        // 限 32 而不是 48，是给前缀和将来改格式留余量。
        if (StringUtils.hasText(requestId)) {
            if (requestId.length() > MAX_REQUEST_ID_LEN) {
                throw new BusinessException(400,
                        "requestId 长度不能超过 " + MAX_REQUEST_ID_LEN + " 个字符");
            }
            if (!REQUEST_ID_PATTERN.matcher(requestId).matches()) {
                throw new BusinessException(400,
                        "requestId 只允许字母、数字、下划线和中划线");
            }
        }

        // ②-0 预约信息校验：服务类商品需要预约时间，实物商品可不填（此处保持统一校验）。
        //      上门服务必须留联系方式和地址，到店服务则不需要。
        validateBooking(booking);

        long start = System.currentTimeMillis();
        Map<String, Object> result = new LinkedHashMap<>();

        // ② 幂等：订单号由请求号决定，同一 requestId 生成的 number 相同，
        //    数据库唯一索引 uk_number 是最后一道防线（并发下两次 countByNumber 都会通过）。
        String number = StringUtils.hasText(requestId)
                ? "PW" + requestId
                : "PW" + System.currentTimeMillis();
        if (orderMapper.countByNumber(number) > 0) {
            throw new BusinessException(409, "这笔下单请求已经处理过，请勿重复提交");
        }

        // ③ 远程：查用户。查不到直接终止，避免往下用空对象。
        UserDTO user = userClient.getById(userId);
        if (user == null || user.getId() == null) {
            throw new BusinessException(409, "用户不存在，无法下单");
        }
        result.put("user", user);

        // ④ 远程：查服务项目，拿真实价格与名称。
        //    价格必须由服务端决定 —— 硬编码会算错（38 元的项目扣 128），
        //    而信任前端传参等于把定价权交给用户。
        Map<String, Object> dish = loadDish(dishId);
        BigDecimal unitPrice = new BigDecimal(String.valueOf(dish.get("price")));
        String dishName = String.valueOf(dish.get("name"));
        result.put("dish", dish);

        LocalDateTime slot = lockAppointmentSlot(booking.getParsedTime());
        if (orderMapper.countBookedAppointments(slot, slot.plusMinutes(30)) >= appointmentSlotCapacity) {
            throw new BusinessException(409, "该预约时段已满，请选择其他时间");
        }

        // ⑤ 远程：扣库存（inventory 侧注册为 Seata 分支事务）
        Map<String, Object> deduct = inventoryClient.deduct(dishId, count);
        result.put("inventory", deduct);
        if (!Boolean.TRUE.equals(deduct.get("success"))) {
            Object message = deduct.get("message");
            // 把下游给的 code 透传上来：库存不足是 409，全局锁冲突是 503。
            // 写死 409 会让「系统繁忙」被当成「业务冲突」，前端提示和重试策略都会错。
            Object code = deduct.get("code");
            int bizCode = code instanceof Number ? ((Number) code).intValue() : 409;
            // 注意这里是 throw 不是 return：库存没扣成功，但全局事务里可能已经有
            // 别的分支（将来的优惠券、积分）改动过数据，必须让整个事务回滚。
            throw new BusinessException(bizCode, message == null ? "库存不足，下单失败" : String.valueOf(message));
        }

        // ⑤ 优惠券核销（可选）
        //    放在扣库存之后：库存都不够就没必要动券，少一次远程调用和一次补偿。
        //    放在写订单之前：算实付金额需要先拿到抵扣额。
        BigDecimal originalAmount = unitPrice.multiply(BigDecimal.valueOf(count));
        BigDecimal discount = BigDecimal.ZERO;
        Long usedCouponId = null;

        if (userCouponId != null) {
            Map<String, Object> used = useCouponOrFail(userCouponId, userId, number, originalAmount);
            Object d = used == null ? null : used.get("discountAmount");
            discount = d == null ? BigDecimal.ZERO : new BigDecimal(String.valueOf(d));
            Object cid = used == null ? null : used.get("couponId");
            usedCouponId = cid == null ? null : Long.valueOf(String.valueOf(cid));
            result.put("coupon", used);
        }
        // 兜底：抵扣不能超过订单金额，否则会出现负数实付
        if (discount.compareTo(originalAmount) > 0) {
            discount = originalAmount;
        }
        BigDecimal amount = originalAmount.subtract(discount);

        // ⑥ 本地：写订单主表 + 明细（同一个库、同一个连接、同一个分支）
        OrderEntity order = new OrderEntity();
        order.setNumber(number);
        order.setUserId(userId);
        order.setAmount(amount);
        order.setOriginalAmount(originalAmount);
        order.setDiscountAmount(discount);
        order.setCouponId(usedCouponId);
        order.setUserCouponId(userCouponId);
        order.setServiceType(booking.getServiceType());
        order.setAppointmentTime(booking.getParsedTime());
        order.setContactName(trimToNull(booking.getContactName()));
        order.setContactPhone(trimToNull(booking.getContactPhone()));
        // 到店服务不需要地址，存 null 而不是空串，避免「有地址但为空」这种脏数据
        order.setAddress(booking.getServiceType() == 1 ? trimToNull(booking.getAddress()) : null);
        order.setRemark(trimToNull(booking.getRemark()));
        order.setOrderTime(LocalDateTime.now());
        try {
            orderMapper.insert(order);
            // 明细存行小计（单价 × 数量）：明细合计 = 订单原价，
            // 再减去优惠才是实付，用户核对时数字能对上。
            orderDetailMapper.insert(dishName, order.getId(), dishId, count, originalAmount);
        } catch (DuplicateKeyException e) {
            // 幂等的第二道防线。
            // 并发时多个请求会同时通过上面的 countByNumber（都查到 0），
            // 只能靠 orders.uk_number 唯一索引挡住后来者。
            // 这里必须翻译成 BusinessException —— 否则 DuplicateKeyException 会走
            // Sentinel 的 fallback 被包成 500「服务内部错误」，
            // 全局异常处理器里那个 409 的 handler 永远收不到
            //（实测 20 并发同一 requestId：1 个 200、10 个 409、9 个 500，就是这个问题）。
            log.warn("订单号冲突，判定为并发重复提交 number={}", number);
            throw new BusinessException(409, "这笔下单请求已经处理过，请勿重复提交");
        }
        log.info("订单已写入 number={} orderId={} 原价={} 优惠={} 实付={}",
                number, order.getId(), originalAmount, discount, amount);

        // ⑥ 把「发通知 / 记订单日志」改成异步消息。
        //    注意位置 —— 在写库之后、在 fail 检查之前注册。
        //    sendAfterCommit 只是「登记一个回调」，真正发送要等方法返回、事务提交后才执行。
        //    所以下面 fail=true 抛异常时：事务回滚 → 回调不执行 → 消息不会发出去。
        //    这就是把消息放在这里而不是随意位置的意义。
        OrderMessage message = new OrderMessage();
        message.setEventType("ORDER_CREATED");
        message.setOrderNo(number);
        message.setOrderId(order.getId());
        message.setUserId(userId);
        message.setDishId(dishId);
        message.setCount(count);
        message.setAmount(amount);
        message.setOrderTime(System.currentTimeMillis());
        orderMessageProducer.sendAfterCommit(message);

        // ⑥-2 再发一条延迟消息，到期后检查是否还没付款。
        //     它会 30 分钟后才被投递，到那时由 OrderCloseListener 决定关不关单。
        //     同样注册在 afterCommit 里：事务回滚了就不该有这条定时炸弹。
        orderMessageProducer.sendDelayClose(message, closeDelaySeconds);

        // ⑦ 模拟失败：验证全局回滚（受开关控制）
        if (fail) {
            throw new RuntimeException("模拟下单后续失败，触发全局回滚");
        }

        result.put("orderNo", number);
        result.put("orderId", order.getId());
        result.put("originalAmount", originalAmount);
        result.put("discountAmount", discount);
        result.put("amount", amount);
        result.put("costMs", System.currentTimeMillis() - start);
        return result;
    }

    /** 上门服务 */
    private static final int SERVICE_TYPE_HOME = 1;
    /** 到店服务 */
    private static final int SERVICE_TYPE_SHOP = 2;

    /**
     * 校验并归一化预约信息。
     *
     * 校验放在最前面（和 count / requestId 一起），失败时不碰远程、不碰数据库，
     * 不会有任何东西需要回滚。
     */
    private void validateBooking(BookingDTO booking) {
        if (booking == null) {
            throw new BusinessException(400, "缺少预约信息");
        }

        Integer type = booking.getServiceType();
        if (type == null || (type != SERVICE_TYPE_HOME && type != SERVICE_TYPE_SHOP)) {
            throw new BusinessException(400, "请选择服务方式（上门服务 / 到店服务）");
        }

        // 时间格式由前端 datetime-local 控件决定，最多两种写法
        LocalDateTime time = parseDateTime(booking.getAppointmentTime());
        if (time == null) {
            throw new BusinessException(400, "请选择期望的服务时间");
        }
        if (!time.isAfter(LocalDateTime.now())) {
            throw new BusinessException(400, "服务时间不能早于当前时间");
        }
        booking.setParsedTime(time);

        if (type == SERVICE_TYPE_HOME) {
            if (!StringUtils.hasText(booking.getContactName())) {
                throw new BusinessException(400, "上门服务需要填写联系人");
            }
            if (!StringUtils.hasText(booking.getContactPhone())) {
                throw new BusinessException(400, "上门服务需要填写联系电话");
            }
            String phone = booking.getContactPhone().trim();
            if (!phone.matches("^1[3-9]\\d{9}$")) {
                throw new BusinessException(400, "联系电话格式不正确");
            }
            if (!StringUtils.hasText(booking.getAddress())) {
                throw new BusinessException(400, "上门服务需要填写服务地址");
            }
        }
    }

    private LocalDateTime lockAppointmentSlot(LocalDateTime time) {
        int slot = time.getHour() * 2 + time.getMinute() / 30;
        if (orderMapper.lockAppointmentSlot(slot) == null) {
            throw new BusinessException(503, "预约时段暂不可用，请稍后重试");
        }
        orderMapper.markAppointmentSlotChanged(slot);
        return time.withMinute(time.getMinute() / 30 * 30).withSecond(0).withNano(0);
    }

    /** 兼容 yyyy-MM-ddTHH:mm 和 yyyy-MM-dd HH:mm 两种写法 */
    private LocalDateTime parseDateTime(String text) {
        if (!StringUtils.hasText(text)) {
            return null;
        }
        String value = text.trim().replace('T', ' ');
        try {
            if (value.length() == 16) {
                return LocalDateTime.parse(value, java.time.format.DateTimeFormatter
                        .ofPattern("yyyy-MM-dd HH:mm"));
            }
            return LocalDateTime.parse(value);
        } catch (Exception e) {
            return null;
        }
    }

    private String trimToNull(String text) {
        return StringUtils.hasText(text) ? text.trim() : null;
    }

    /**
     * 查服务项目，查不到 / 已下架直接终止。
     *
     * 和 useCouponOrFail 一样，Feign 的 404 会被包成 FeignException，
     * 不翻译的话会走 Sentinel fallback 变成 500「下单失败」，用户看不懂。
     */
    private Map<String, Object> loadDish(Long dishId) {
        Map<String, Object> dish;
        try {
            dish = catalogClient.getDish(dishId);
        } catch (FeignException e) {
            if (e.status() == 404) {
                throw new BusinessException(404, "服务项目不存在: " + dishId);
            }
            log.error("查询服务项目失败 dishId={} status={}", dishId, e.status(), e);
            throw new BusinessException(503, "服务项目信息暂时不可用，请稍后重试");
        }
        if (dish == null || dish.get("id") == null) {
            throw new BusinessException(404, "服务项目不存在: " + dishId);
        }
        if (!"ON_SALE".equals(String.valueOf(dish.get("status")))) {
            throw new BusinessException(409, "该服务项目已下架");
        }
        return dish;
    }

    /**
     * 调 seckill 核销券，并把下游的业务错误翻译成本服务的 BusinessException。
     *
     * 为什么必须翻译：Feign 默认把非 2xx 统一抛成 FeignException，
     * 这个异常不是 BusinessException，会被 Sentinel 的 fallback 接走，
     * 用户看到的就变成 500「下单失败，请稍后重试」——
     * 明明原因是「券已经被用过了」，提示却完全无关。
     */
    private Map<String, Object> useCouponOrFail(Long userCouponId, Long userId,
                                                String orderNo, BigDecimal amount) {
        try {
            return seckillClient.useCoupon(internalToken, userCouponId, userId, orderNo, amount);
        } catch (FeignException e) {
            String message = extractMessage(e.contentUTF8());
            log.warn("券核销失败 userCouponId={} orderNo={} status={} message={}",
                    userCouponId, orderNo, e.status(), message);
            // 超时及上游故障不是“券不可用”的业务结论，事务仍交给 Seata 回滚。
            if (e.status() <= 0 || e.status() >= 500) {
                throw new BusinessException(503, "优惠券服务暂时不可用，请稍后重试");
            }
            throw new BusinessException(e.status(), message == null ? "优惠券使用失败" : message);
        }
    }

    /** 从下游错误响应体里取 message，避免为此引入额外的 JSON 解析依赖 */
    private String extractMessage(String body) {
        if (body == null || body.isEmpty()) {
            return null;
        }
        int key = body.indexOf("\"message\"");
        if (key < 0) {
            return null;
        }
        int start = body.indexOf('"', key + 9);
        if (start < 0) {
            return null;
        }
        int end = body.indexOf('"', start + 1);
        if (end < 0) {
            return null;
        }
        return body.substring(start + 1, end);
    }


    /**
     * 支付订单（模拟支付）。
     *
     * 真实支付要接第三方回调、对账、退款流程，这里只实现「用户点确认支付」这一步：
     * 状态 1（待付款） -> 2（已付款），并记录支付时间。
     *
     * 幂等靠 SQL 的 `status = 1` 条件：重复调用第二次影响 0 行，
     * 此时再查一次当前状态，如果本来就已支付就返回成功 ——
     * 用户连点两次支付不该看到报错。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> pay(Long orderId, Long userId) {
        if (orderId == null || orderId <= 0) {
            throw new BusinessException(400, "订单 id 非法");
        }

        Map<String, Object> order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BusinessException(404, "订单不存在: " + orderId);
        }
        if (userId != null && !String.valueOf(userId).equals(String.valueOf(order.get("userId")))) {
            throw new BusinessException(403, "不能支付别人的订单");
        }

        int updated = orderMapper.markPaid(orderId);
        if (updated == 0) {
            Object status = order.get("status");
            int s = status instanceof Number ? ((Number) status).intValue() : -1;
            if (s == STATUS_CANCELLED) {
                throw new BusinessException(409, "订单已取消，无法支付");
            }
            if (s != STATUS_PAID) {
                throw new BusinessException(409, "订单当前状态不可支付");
            }
            // 已经是已付款：按幂等处理，直接返回最新数据
        }

        Map<String, Object> latest = orderMapper.selectById(orderId);
        log.info("订单支付成功 orderId={} 实付={}", orderId, latest.get("amount"));
        return latest;
    }

    /**
     * 关闭超时未支付的订单。
     *
     * 由 OrderCloseListener 在延迟消息到期后调用。
     *
     * ## 为什么这里也要全局事务
     * 关单要动两处：orders.status（order 库）+ stock_bucket.quantity（inventory 库）。
     * 如果只改了状态、恢复库存失败，用户会看到「订单已关闭但库存没退」——
     * 这正是 那个问题的镜像版本。
     *
     * ## 幂等靠什么
     * updateStatus 的 WHERE 带了 `status = 1`：
     *   - 用户已经付款（status=2）→ 影响 0 行 → 直接返回，不动库存
     *   - 已经关过一次（status=6）→ 同样 0 行 → 不会重复退库存
     * 所以延迟消息重复投递也不会把库存退两次。
     *
     * ## 一个容易被追问的点
     * 为什么不用「先 SELECT status，再 if 判断」？
     * 并发下两个消费者可能同时查到「待付款」，然后都去关单。
     * 把状态判断放进 UPDATE 的 WHERE 里，让数据库来裁决，
     * 这是状态机幂等的标准写法。
     */
    @GlobalTransactional(name = "close-order", rollbackFor = Exception.class)
    @Transactional(rollbackFor = Exception.class)
    public boolean closeOrder(Long orderId) {
        Map<String, Object> order = orderMapper.selectById(orderId);
        if (order == null || toInt(order.get("status")) != STATUS_PENDING_PAY
                || timestamp(order.get("orderTime")).isAfter(LocalDateTime.now().minusSeconds(closeDelaySeconds))) {
            return false;
        }
        return endOrder(orderId, order, STATUS_CANCELLED, "超时未支付，系统自动关闭");
    }

    // ------------------------------------------------------------------
    // 订单状态流转（管理端驱动）
    //
    // 状态机：
    //   1 待付款 → 2 待服务 → 3 服务中 → 4 待确认 → 5 服务已完成
    //   1/2 → 6 已取消（用户取消 / 超时自动关单）
    //
    // 所有流转都走 updateById：SQL 的 WHERE 带 `status = #{from}`，
    // 让数据库裁决，并发下第二个请求影响 0 行，不会跳状态。
    // ------------------------------------------------------------------

    /** 订单状态的中文名，给管理端和用户端共用 */
    private static final Map<Integer, String> STATUS_TEXT = new LinkedHashMap<>();

    static {
        STATUS_TEXT.put(1, "待付款");
        STATUS_TEXT.put(2, "待服务");
        STATUS_TEXT.put(3, "服务中");
        STATUS_TEXT.put(4, "待确认");
        STATUS_TEXT.put(5, "服务已完成");
        STATUS_TEXT.put(6, "已取消");
        STATUS_TEXT.put(7, "已退款");
    }

    /**
     * 推进订单状态。
     *
     * @param orderId 订单 id
     * @param action  动作：accept / start / service-complete / complete / cancel
     *
     * 为什么用「动作」而不是直接传目标状态：
     *   如果允许前端传任意 toStatus，就能出现「待付款直接跳已完成」这种非法流转。
     *   用动作名，服务端自己决定 from 和 to，前端没有发挥空间。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> advance(Long orderId, String action) {
        if (orderId == null || orderId <= 0) {
            throw new BusinessException(400, "订单 id 非法");
        }
        if (action == null || action.trim().isEmpty()) {
            throw new BusinessException(400, "缺少动作参数");
        }

        Map<String, Object> order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BusinessException(404, "订单不存在: " + orderId);
        }
        int current = toInt(order.get("status"));

        int from;
        int to;
        String reason = null;

        switch (action.trim()) {
            // 宠物门店履约：待服务 →(开始服务)→ 服务中 →(客户确认)→ 服务已完成。
            // ship / deliver 仍作为旧版管理端的兼容别名保留。
            case "accept":
            case "start":
            case "ship":
                from = STATUS_PAID;
                to = STATUS_SHIPPED;
                break;
            case "service-complete":
                from = STATUS_SHIPPED;
                to = STATUS_COMPLETED;
                break;
            case "deliver":
                from = STATUS_SHIPPED;
                to = STATUS_DELIVERING;
                break;
            case "complete":
                if (current == STATUS_SHIPPED) {
                    from = STATUS_SHIPPED;
                } else if (current == STATUS_DELIVERING) {
                    from = STATUS_DELIVERING;
                } else {
                    throw new BusinessException(409,
                            "当前状态（" + statusText(current) + "）无法完成服务");
                }
                to = STATUS_COMPLETED;
                break;
            default:
                throw new BusinessException(400, "不支持的动作: " + action);
        }

        int affected = orderMapper.advanceStatus(orderId, from, to, reason);
        if (affected == 0) {
            // 影响 0 行说明状态不是预期的那个 —— 可能是并发下别人先改了，
            // 或者本来就不该改（比如已完成后再取消）。
            throw new BusinessException(409,
                    "订单当前是「" + statusText(current) + "」，无法执行该操作");
        }

        Map<String, Object> latest = orderMapper.selectById(orderId);
        log.info("订单状态流转 orderId={} {} -> {} action={}",
                orderId, statusText(current), statusText(to), action);
        return latest;
    }

    /**
     * 用户主动取消订单（仅限待付款）。
     *
     * ## 和退款的区别
     *   取消：status=1，**没付过钱**，不需要退款，只需要还名额、退券
     *   退款：status=2/3，**已经付过钱**，要退钱 + 还名额 + 退券
     *
     * 不把两者合并成「取消」：付过钱的订单叫取消会让人以为钱不用退，
     * 那是两个完全不同的业务动作，用户预期也不同。
     *
     * ## 一致性
     * 和退款一样：先退券（失败抛异常回滚），再改状态，最后还库存。
     * 库存恢复走全局事务，失败会回滚订单状态，不会出现「订单取消了但名额没还」。
     */
    @GlobalTransactional(name = "cancel-order", rollbackFor = Exception.class)
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> cancelByUser(Long orderId, Long userId, String reason) {
        if (orderId == null || orderId <= 0) {
            throw new BusinessException(400, "订单 id 非法");
        }

        Map<String, Object> order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BusinessException(404, "订单不存在: " + orderId);
        }
        if (userId != null && !String.valueOf(userId).equals(String.valueOf(order.get("userId")))) {
            throw new BusinessException(403, "只能取消自己的订单");
        }

        int current = toInt(order.get("status"));
        if (current == STATUS_CANCELLED) {
            throw new BusinessException(409, "订单已取消，请勿重复提交");
        }
        if (current != STATUS_PENDING_PAY) {
            throw new BusinessException(409,
                    "当前状态（" + statusText(current) + "）不能取消，已付款请申请退款");
        }

        String cancelReason = StringUtils.hasText(reason) ? reason.trim() : "用户主动取消";

        return endOrderOrReject(orderId, order, STATUS_CANCELLED, cancelReason);
    }

    /** 根据当前订单状态只读判断退款资格，不会更改订单。 */
    @Transactional(readOnly = true)
    public Map<String, Object> refundEligibility(Long orderId, Long userId) {
        if (orderId == null || orderId <= 0) {
            throw new BusinessException(400, "订单 id 非法");
        }

        Map<String, Object> order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BusinessException(404, "订单不存在");
        }
        if (userId != null && !String.valueOf(userId).equals(String.valueOf(order.get("userId")))) {
            throw new BusinessException(403, "只能查询本人订单的退款资格");
        }

        int status = toInt(order.get("status"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderId", orderId);
        result.put("number", order.get("number"));
        result.put("status", status);
        result.put("statusText", statusText(status));
        result.put("eligible", isRefundableStatus(status));
        result.put("message", refundEligibilityMessage(status));
        return result;
    }

    private boolean isRefundableStatus(int status) {
        return status == STATUS_PAID || status == STATUS_SHIPPED;
    }

    private String refundEligibilityMessage(int status) {
        if (isRefundableStatus(status)) {
            return "当前状态可申请退款；提交申请时会再次校验订单状态。";
        }
        if (status == STATUS_PENDING_PAY) {
            return "待付款订单可直接取消，不需要申请退款。";
        }
        if (status == STATUS_DELIVERING || status == STATUS_COMPLETED) {
            return "当前状态不支持在此流程退款，可联系门店处理。";
        }
        if (status == STATUS_CANCELLED) {
            return "订单已取消，不可申请退款。";
        }
        if (status == STATUS_REFUNDED) {
            return "订单已退款，请勿重复申请。";
        }
        return "当前订单状态暂不支持申请退款，请联系门店确认。";
    }

    /**
     * 退款。
     *
     * ## 为什么这个方法要处理三个库
     * 退款不只是把订单标成「已退款」，还要：
     *   1. order 库   —— 改订单状态 + 留退款记录
     *   2. inventory  —— 把占用的名额还回去（用户不来了，名额应该给别人）
     *   3. seckill    —— 把核销掉的优惠券退给用户（否则用户白花钱）
     *
     * 订单、库存和优惠券都加入同一个 Seata 事务。
     *
     * ## 哪些状态能退
     *   待服务(2)、服务中(3) 可以退。
     *   待确认(4)、已完成(5) 不支持当前流程退款。
     *   待付款(1) 不用退，直接取消即可。
     */
    @GlobalTransactional(name = "refund-order", rollbackFor = Exception.class)
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> refund(Long orderId, Long userId, String reason) {
        if (orderId == null || orderId <= 0) {
            throw new BusinessException(400, "订单 id 非法");
        }

        Map<String, Object> order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BusinessException(404, "订单不存在: " + orderId);
        }
        if (userId != null && !String.valueOf(userId).equals(String.valueOf(order.get("userId")))) {
            throw new BusinessException(403, "只能退款自己的订单");
        }

        int current = toInt(order.get("status"));
        if (current == STATUS_REFUNDED) {
            throw new BusinessException(409, "该订单已退款，请勿重复申请");
        }
        // 待服务、服务中都可申请退款；待确认/服务已完成需要走售后流程，这里不支持
        if (!isRefundableStatus(current)) {
            throw new BusinessException(409,
                    "当前状态（" + statusText(current) + "）不支持退款");
        }

        String refundReason = StringUtils.hasText(reason) ? reason.trim() : "用户申请退款";

        return endOrderOrReject(orderId, order, STATUS_REFUNDED, refundReason);
    }

    @GlobalTransactional(name = "merchant-cancel-order", rollbackFor = Exception.class)
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> cancelByMerchant(Long orderId) {
        Map<String, Object> order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BusinessException(404, "订单不存在: " + orderId);
        }
        int current = toInt(order.get("status"));
        if (current == STATUS_PENDING_PAY) {
            return endOrderOrReject(orderId, order, STATUS_CANCELLED, "商家取消订单");
        }
        if (current == STATUS_PAID) {
            return endOrderOrReject(orderId, order, STATUS_REFUNDED, "商家取消订单并模拟退款");
        }
        throw new BusinessException(409, "当前状态（" + statusText(current) + "）不允许商家取消");
    }

    private Map<String, Object> endOrderOrReject(Long orderId, Map<String, Object> order,
                                                int target, String reason) {
        if (!endOrder(orderId, order, target, reason)) {
            throw new BusinessException(409, "订单状态已变化，请刷新后重试");
        }
        return orderMapper.selectById(orderId);
    }

    private boolean endOrder(Long orderId, Map<String, Object> order, int target, String reason) {
        Object appointmentTime = order.get("appointmentTime");
        if (appointmentTime != null) {
            lockAppointmentSlot(timestamp(appointmentTime));
        }
        int affected = target == STATUS_REFUNDED
                ? orderMapper.refund(orderId, reason)
                : orderMapper.advanceStatus(orderId, STATUS_PENDING_PAY, STATUS_CANCELLED, reason);
        if (affected == 0) {
            return false;
        }

        Object userCouponId = order.get("userCouponId");
        if (userCouponId != null) {
            try {
                seckillClient.releaseCoupon(internalToken,
                        ((Number) userCouponId).longValue(), String.valueOf(order.get("number")));
            } catch (FeignException e) {
                log.error("订单退券失败 orderId={} status={}", orderId, e.status(), e);
                throw new BusinessException(500, "退还优惠券失败，订单操作未完成");
            }
        }

        List<Map<String, Object>> details = orderMapper.selectDetailForRefund(orderId);
        if (details.isEmpty()) {
            throw new BusinessException(500, "订单缺少服务明细，无法退还名额，请联系客服");
        }
        for (Map<String, Object> detail : details) {
            Map<String, Object> restore = inventoryClient.restore(
                    ((Number) detail.get("dishId")).longValue(),
                    ((Number) detail.get("number")).intValue());
            if (!Boolean.TRUE.equals(restore.get("success"))) {
                log.error("订单库存恢复失败 orderId={} resp={}", orderId, restore);
                throw new BusinessException(500, "恢复名额失败，订单操作未完成");
            }
        }
        log.info("订单结束 orderId={} 状态={} 原因={}", orderId, statusText(target), reason);
        return true;
    }

    private LocalDateTime timestamp(Object value) {
        if (value instanceof LocalDateTime) {
            return (LocalDateTime) value;
        }
        if (value instanceof java.sql.Timestamp) {
            return ((java.sql.Timestamp) value).toLocalDateTime();
        }
        return LocalDateTime.parse(String.valueOf(value).replace(' ', 'T'), DateTimeFormatter.ISO_LOCAL_DATE_TIME);
    }

    private String statusText(int status) {
        String text = STATUS_TEXT.get(status);
        return text == null ? ("状态" + status) : text;
    }

    private int toInt(Object value) {
        return value instanceof Number ? ((Number) value).intValue() : -1;
    }

    // ------------------------------------------------------------------
    // 查询（前端订单列表 / 详情）
    // ------------------------------------------------------------------

    /**
     * 分页查订单。
     *
     * @param userId 可选，按用户过滤
     * @param status 可选，1 待付款 / 2 待服务 / 6 已取消
     */
    public Map<String, Object> page(Long userId, Integer status, Integer page, Integer size) {
        int p = (page == null || page < 1) ? 1 : page;
        int s = (size == null || size < 1 || size > 100) ? 10 : size;

        long total = orderMapper.countPage(userId, status);
        java.util.List<Map<String, Object>> records =
                orderMapper.selectPage(userId, status, (p - 1) * s, s);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("page", p);
        result.put("size", s);
        result.put("records", records);
        return result;
    }

    /**
     * 订单详情：主表 + 明细。
     * 明细单独一次查询，而不是 JOIN —— 订单是 1:N，JOIN 会把主表字段重复 N 遍。
     */
    public Map<String, Object> detail(Long id) {
        Map<String, Object> order = orderMapper.selectById(id);
        if (order == null) {
            throw new BusinessException(404, "订单不存在 id=" + id);
        }

        Map<String, Object> result = new LinkedHashMap<>(order);
        result.put("details", orderDetailMapper.selectByOrderId(id));
        return result;
    }

    /**
     * 管理端概览统计：订单总数 / 已支付 / 营收 / 状态分布 / 近 7 天趋势。
     *
     * 近 7 天的日期序列在这里补齐：SQL 只会返回「有订单的日期」，
     * 中间空一天不补，图表就会断档、x 轴也会错位。
     */
    public Map<String, Object> stats() {
        long totalOrders = orderMapper.countPage(null, null);
        long paidOrders = orderMapper.countPaid();
        BigDecimal revenue = orderMapper.sumRevenue();

        Map<String, Object> statusCounts = new LinkedHashMap<>();
        for (Map<String, Object> row : orderMapper.countGroupByStatus()) {
            statusCounts.put(String.valueOf(row.get("status")), row.get("cnt"));
        }

        LocalDate today = LocalDate.now();
        Map<String, Map<String, Object>> byDay = new HashMap<>();
        for (Map<String, Object> row : orderMapper.dailyStats(today.minusDays(6).atStartOfDay())) {
            byDay.put(String.valueOf(row.get("day")), row);
        }

        List<Map<String, Object>> daily = new ArrayList<>(7);
        for (int i = 6; i >= 0; i--) {
            String day = today.minusDays(i).toString();
            Map<String, Object> hit = byDay.get(day);

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("day", day);
            item.put("orders", hit == null ? 0 : hit.get("orders"));
            item.put("revenue", hit == null ? BigDecimal.ZERO : hit.get("revenue"));
            daily.add(item);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("totalOrders", totalOrders);
        result.put("paidOrders", paidOrders);
        result.put("revenue", revenue);
        result.put("statusCounts", statusCounts);
        result.put("daily", daily);
        return result;
    }

    /**
     * 门店预约日历：按自然日返回到店/上门服务安排。
     * 先复用订单表中的预约字段形成可运行闭环，后续可继续挂接美容师、工位和宠物档案。
     */
    public Map<String, Object> appointmentCalendar(LocalDate date) {
        LocalDate target = date == null ? LocalDate.now() : date;
        LocalDateTime start = target.atStartOfDay();
        LocalDateTime end = target.plusDays(1).atStartOfDay();
        List<Map<String, Object>> records = orderMapper.selectAppointmentCalendar(start, end);

        Map<String, Integer> statusCounts = new LinkedHashMap<>();
        statusCounts.put("待付款", 0);
        statusCounts.put("待服务", 0);
        statusCounts.put("服务中", 0);
        statusCounts.put("待确认", 0);
        statusCounts.put("服务已完成", 0);
        for (Map<String, Object> record : records) {
            String text = statusText(toInt(record.get("status")));
            statusCounts.put(text, statusCounts.getOrDefault(text, 0) + 1);
            record.put("statusText", text);
            Object type = record.get("serviceType");
            record.put("serviceMode", "1".equals(String.valueOf(type)) ? "上门服务" : "到店服务");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("date", target.toString());
        result.put("total", records.size());
        result.put("statusCounts", statusCounts);
        result.put("records", records);
        return result;
    }
}
