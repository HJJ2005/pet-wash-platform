package com.hjj.petwash.order.service;

import com.hjj.petwash.order.client.CatalogClient;
import com.hjj.petwash.order.client.InventoryClient;
import com.hjj.petwash.order.client.SeckillClient;
import com.hjj.petwash.order.client.UserClient;
import com.hjj.petwash.order.dto.BookingDTO;
import com.hjj.petwash.order.dto.UserDTO;
import com.hjj.petwash.order.exception.BusinessException;
import com.hjj.petwash.order.mapper.OrderDetailMapper;
import com.hjj.petwash.order.mapper.OrderMapper;
import com.hjj.petwash.order.mq.OrderMessageProducer;
import feign.FeignException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrderCouponDependencyTest {
    @Mock private OrderMapper orderMapper;
    @Mock private OrderDetailMapper orderDetailMapper;
    @Mock private OrderMessageProducer orderMessageProducer;
    @Mock private UserClient userClient;
    @Mock private CatalogClient catalogClient;
    @Mock private InventoryClient inventoryClient;
    @Mock private SeckillClient seckillClient;
    @InjectMocks private OrderService orderService;

    private BookingDTO booking;

    @BeforeEach
    void prepareValidOrder() {
        booking = new BookingDTO();
        booking.setServiceType(2);
        booking.setAppointmentTime(LocalDate.now().plusDays(1) + "T15:00");
        ReflectionTestUtils.setField(orderService, "appointmentSlotCapacity", 3);
        UserDTO user = new UserDTO();
        user.setId(7L);
        when(userClient.getById(7L)).thenReturn(user);
        when(catalogClient.getDish(42L)).thenReturn(Map.of(
                "id", 42L, "name", "洗护", "price", "128", "status", "ON_SALE"));
        when(orderMapper.lockAppointmentSlot(anyInt())).thenReturn(30);
        when(inventoryClient.deduct(42L, 1)).thenReturn(Map.of("success", true));
    }

    @Test
    void couponTimeoutDoesNotBecomeBusinessRejectionOrWriteOrder() {
        assertCouponFailure(-1, "", 503, "优惠券服务暂时不可用，请稍后重试");
    }

    @Test
    void couponServerFailureDoesNotExposeUpstreamMessageOrWriteOrder() {
        assertCouponFailure(500, "{\"message\":\"internal detail\"}", 503,
                "优惠券服务暂时不可用，请稍后重试");
    }

    @Test
    void couponBusinessConflictKeepsItsReasonAndDoesNotWriteOrder() {
        assertCouponFailure(409, "{\"message\":\"优惠券已使用\"}", 409, "优惠券已使用");
    }

    private void assertCouponFailure(int upstreamStatus, String body, int expectedStatus, String message) {
        FeignException failure = mock(FeignException.class);
        when(failure.status()).thenReturn(upstreamStatus);
        when(failure.contentUTF8()).thenReturn(body);
        when(seckillClient.useCoupon(any(), eq(9L), eq(7L), anyString(), any()))
                .thenThrow(failure);

        BusinessException error = assertThrows(BusinessException.class,
                () -> orderService.createOrder(7L, 42L, 1, "coupon-test", 9L, booking, false));

        assertEquals(expectedStatus, error.getCode());
        assertEquals(message, error.getMessage());
        verify(orderMapper, never()).insert(any());
        verifyNoInteractions(orderDetailMapper, orderMessageProducer);
    }
}
