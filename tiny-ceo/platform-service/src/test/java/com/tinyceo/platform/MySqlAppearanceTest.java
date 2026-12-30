package com.tinyceo.platform;

import com.tinyceo.contracts.AppearanceSettings;
import com.tinyceo.contracts.UpdateAppearanceRequest;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
final class MySqlAppearanceTest {
    @Test void workspaceAppearancePersistsAndRejectsStaleOrInvalidChanges() throws Exception {
        Database db=new Database(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USER"),System.getenv("DB_TEST_PASSWORD"));
        db.migrate();
        Access access=new Access(db);
        Access.Session first=access.guest(null), second=access.guest(null);
        TicketStore tickets=new TicketStore(db);
        OfficeStore office=new OfficeStore(db,tickets);
        SettingsStore settings=new SettingsStore(db,tickets);
        AppearanceSettings initial=office.snapshot(first.token()).getSettings().getAppearance();
        assertEquals("LIGHT",initial.getTheme());
        assertEquals("#526F87",initial.getAccentColor());
        assertEquals(1,initial.getVersion());
        UpdateAppearanceRequest edit=request("DARK","#829bb5",1);
        AppearanceSettings saved=settings.updateAppearance(first.token(),edit);
        assertEquals("DARK",saved.getTheme());
        assertEquals("#829BB5",saved.getAccentColor());
        assertEquals(2,saved.getVersion());
        assertEquals(saved,new OfficeStore(db,tickets).snapshot(access.guest(first.token()).token()).getSettings().getAppearance());
        assertEquals(initial,office.snapshot(second.token()).getSettings().getAppearance());
        assertEquals(Status.Code.ABORTED,assertThrows(StatusRuntimeException.class,
            ()->settings.updateAppearance(first.token(),request("BRIGHT","#AABBCC",1))).getStatus().getCode());
        assertEquals(Status.Code.INVALID_ARGUMENT,assertThrows(StatusRuntimeException.class,
            ()->settings.updateAppearance(first.token(),request("DARK","url(evil)",2))).getStatus().getCode());
        assertEquals(Status.Code.INVALID_ARGUMENT,assertThrows(StatusRuntimeException.class,
            ()->settings.updateAppearance(first.token(),request("UNKNOWN","#AABBCC",2))).getStatus().getCode());
        assertEquals(Status.Code.UNAUTHENTICATED,assertThrows(StatusRuntimeException.class,
            ()->settings.updateAppearance(access.customer(first.token(),null).token(),request("LIGHT","#526F87",2))).getStatus().getCode());
        assertEquals(saved,settings.updateAppearance(first.token(),request("DARK","#829BB5",2)));
        assertEquals(saved,office.snapshot(first.token()).getSettings().getAppearance());
        int eventCount=db.tx(c->Database.one(c,"SELECT COUNT(*) FROM event_outbox WHERE workspace_id=? AND event_type='SETTINGS_APPEARANCE_UPDATED'",
            row->row.getInt(1),first.actor().workspace()));
        assertEquals(1,eventCount);
    }

    private static UpdateAppearanceRequest request(String theme,String accent,long version) {
        return UpdateAppearanceRequest.newBuilder().setTheme(theme).setAccentColor(accent).setExpectedVersion(version).build();
    }
}
