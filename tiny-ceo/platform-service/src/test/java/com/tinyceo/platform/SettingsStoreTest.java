package com.tinyceo.platform;

import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SettingsStoreTest {
    @Test void stateNamesArePredictable() {
        assertEquals("COFFEE_BREAK",SettingsStore.normalizeName(" coffee - break "));
        assertEquals("ONLINE",SettingsStore.normalizeName("Online"));
        assertThrows(StatusRuntimeException.class,()->SettingsStore.normalizeName(" "));
        assertThrows(StatusRuntimeException.class,()->SettingsStore.normalizeName("1state"));
        assertThrows(StatusRuntimeException.class,()->SettingsStore.normalizeName("<script>"));
    }
}
