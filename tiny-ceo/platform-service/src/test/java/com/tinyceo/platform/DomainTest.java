package com.tinyceo.platform;

import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DomainTest {
    @Test void uuidValidation() {
        UUID id=UUID.randomUUID();
        assertEquals(id,Database.parseId(id.toString()));
        assertEquals(16,Database.bytes(id).length);
        assertThrows(StatusRuntimeException.class,()->Database.parseId("1-1-1-1-1"));
    }

    @Test void requestDigestIsUnambiguous() {
        assertArrayEquals(Access.digest("a","bc"),Access.digest("a","bc"));
        assertFalse(java.util.Arrays.equals(Access.digest("a","bc"),Access.digest("ab","c")));
        assertThrows(StatusRuntimeException.class,()->Access.requireHash(Access.digest("a"),"b"));
    }

    @Test void choiceAndVersionValidate() {
        assertEquals("CHAT",Domain.choice("chat",Set.of("CHAT","EMAIL"),"channel"));
        assertThrows(StatusRuntimeException.class,()->Domain.choice("social",Set.of("CHAT","EMAIL"),"channel"));
        assertEquals(Status.Code.ABORTED,assertThrows(StatusRuntimeException.class,()->Domain.version(1,2)).getStatus().getCode());
        assertThrows(StatusRuntimeException.class,()->Domain.text("   ","name",80));
    }
}
