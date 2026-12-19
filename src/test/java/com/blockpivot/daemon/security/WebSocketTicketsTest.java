package com.blockpivot.daemon.security;

import org.junit.jupiter.api.Test;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class WebSocketTicketsTest {
    @Test void ticketIsSingleUseAndInstanceBound() {
        var tickets = new WebSocketTickets();
        UUID instance = UUID.randomUUID();
        String token = tickets.issue(instance);
        assertNull(tickets.consume(token, UUID.randomUUID()));
        assertEquals(instance, tickets.consume(token, instance));
        assertNull(tickets.consume(token, instance));
        assertEquals(0, tickets.size());
    }
}
