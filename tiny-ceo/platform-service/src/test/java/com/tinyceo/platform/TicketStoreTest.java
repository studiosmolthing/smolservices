package com.tinyceo.platform;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TicketStoreTest {
    @Test void messageBudgetUsesUtf8Bytes() {
        TicketStore.validateMessageBudget(TicketStore.MAX_WORKSPACE_MESSAGE_BYTES-3,"鳥");
        assertEquals(Status.Code.RESOURCE_EXHAUSTED,assertThrows(StatusRuntimeException.class,
            ()->TicketStore.validateMessageBudget(TicketStore.MAX_WORKSPACE_MESSAGE_BYTES-2,"鳥")).getStatus().getCode());
    }

}
