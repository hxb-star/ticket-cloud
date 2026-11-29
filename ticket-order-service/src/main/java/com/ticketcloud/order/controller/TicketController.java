package com.ticketcloud.order.controller;

import com.ticketcloud.common.context.UserContext;
import com.ticketcloud.common.result.Result;
import com.ticketcloud.order.dto.TicketResponse;
import com.ticketcloud.order.service.TicketService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/order")
public class TicketController {

    private final TicketService ticketService;

    public TicketController(TicketService ticketService) {
        this.ticketService = ticketService;
    }

    /** 字面量 /tickets/my 优先于 /{orderNo}，不会与订单详情冲突。 */
    @GetMapping("/tickets/my")
    public Result<List<TicketResponse>> myTickets(HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        return Result.success(ticketService.listByUser(userId));
    }

    @GetMapping("/{orderNo}/tickets")
    public Result<List<TicketResponse>> orderTickets(@PathVariable String orderNo,
                                                     HttpServletRequest request) {
        Long userId = UserContext.requireUserId(request);
        return Result.success(ticketService.listByOrder(userId, orderNo));
    }
}
