package com.hjj.petwash.order.service;

import com.hjj.petwash.order.exception.BusinessException;
import com.hjj.petwash.order.mapper.OrderMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderPaymentTest {

    @Mock
    private OrderMapper orderMapper;

    @InjectMocks
    private OrderService orderService;

    @Test
    void repeatedSimulationPaymentIsIdempotentForAlreadyPaidOrder() {
        Map<String, Object> alreadyPaid = order(1L, 7L, 2);
        when(orderMapper.selectById(1L)).thenReturn(alreadyPaid, alreadyPaid);
        when(orderMapper.markPaid(1L)).thenReturn(0);

        Map<String, Object> result = orderService.pay(1L, 7L);

        assertEquals(2, result.get("status"));
        verify(orderMapper).markPaid(1L);
        verify(orderMapper, org.mockito.Mockito.times(2)).selectById(1L);
    }

    @Test
    void cancelledOrderCannotBePaid() {
        when(orderMapper.selectById(1L)).thenReturn(order(1L, 7L, 6));
        when(orderMapper.markPaid(1L)).thenReturn(0);

        BusinessException error = assertThrows(
                BusinessException.class, () -> orderService.pay(1L, 7L));

        assertEquals(409, error.getCode());
        verify(orderMapper).markPaid(1L);
        verify(orderMapper).selectById(1L);
    }

    @Test
    void anotherUsersOrderCannotBePaid() {
        when(orderMapper.selectById(1L)).thenReturn(order(1L, 99L, 1));

        BusinessException error = assertThrows(
                BusinessException.class, () -> orderService.pay(1L, 7L));

        assertEquals(403, error.getCode());
        verify(orderMapper, never()).markPaid(1L);
    }

    private Map<String, Object> order(Long id, Long userId, int status) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", id);
        row.put("number", "PW-" + id);
        row.put("userId", userId);
        row.put("status", status);
        return row;
    }
}
