package com.hjj.petwash.order.service;

import com.hjj.petwash.order.exception.BusinessException;
import com.hjj.petwash.order.mapper.OrderMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class OrderCreateValidationTest {

    @Mock
    private OrderMapper orderMapper;

    @InjectMocks
    private OrderService orderService;

    @Test
    void rejectsZeroCountBeforeDatabaseOrDownstreamCalls() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> orderService.createOrder(7L, 42L, 0, "request-1", null, null, false));

        assertEquals(400, error.getCode());
        verifyNoInteractions(orderMapper);
    }

    @Test
    void rejectsNegativeCountBeforeDatabaseOrDownstreamCalls() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> orderService.createOrder(7L, 42L, -1, "request-1", null, null, false));

        assertEquals(400, error.getCode());
        verifyNoInteractions(orderMapper);
    }

    @Test
    void rejectsCountOverLimitBeforeDatabaseOrDownstreamCalls() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> orderService.createOrder(7L, 42L, 101, "request-1", null, null, false));

        assertEquals(400, error.getCode());
        verifyNoInteractions(orderMapper);
    }

    @Test
    void rejectsInvalidRequestIdBeforeDatabaseOrDownstreamCalls() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> orderService.createOrder(7L, 42L, 1, "request/../1", null, null, false));

        assertEquals(400, error.getCode());
        verifyNoInteractions(orderMapper);
    }

    @Test
    void rejectsMissingBookingBeforeDatabaseOrDownstreamCalls() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> orderService.createOrder(7L, 42L, 1, "request-1", null, null, false));

        assertEquals(400, error.getCode());
        verifyNoInteractions(orderMapper);
    }
}
