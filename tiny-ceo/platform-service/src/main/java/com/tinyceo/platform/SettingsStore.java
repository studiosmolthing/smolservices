package com.tinyceo.platform;

import com.tinyceo.contracts.*;
import io.grpc.Status;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static com.tinyceo.platform.Access.*;
import static com.tinyceo.platform.Database.*;
import static com.tinyceo.platform.Domain.*;

/** Workspace-scoped state definitions, routing capacity and timeout policy. */
final class SettingsStore {
    private static final Set<String> DESTINATIONS=Set.of("DESK","COFFEE","SOFA","FOOSBALL","MUAY_THAI","TABLE_TENNIS");
    private static final String STATES="""
        SELECT state_id,name,colour,is_core,chat_eligible,email_eligible,destination_kind,version
        FROM states WHERE workspace_id=? AND deleted_at IS NULL
        """;
    private final Database db;
    private final TicketStore tickets;

    SettingsStore(Database db,TicketStore tickets){this.db=db;this.tickets=tickets;}

    static OfficeSettings snapshot(Connection c,UUID workspace) throws SQLException {
        return OfficeSettings.newBuilder()
            .addAllStates(list(c,STATES+"""
                ORDER BY CASE WHEN is_core AND name='ONLINE' THEN 0 WHEN is_core AND name='AWAY' THEN 1
                    WHEN is_core AND name='OFFLINE' THEN 2 ELSE 3 END,created_at,state_id
                """,SettingsStore::state,workspace))
            .setPolicies(policy(c,workspace)).setAppearance(appearance(c,workspace)).build();
    }

    StateDefinition create(String session,CreateStateRequest r) {
        UUID id=parseId(r.getStateId());
        Values values=values(r.getName(),r.getColour(),r.getChatEligible(),r.getEmailEligible(),r.getDestination());
        return db.tx(c->{
            UUID workspace=require(c,session,OFFICE).workspace();
            lockWorkspace(c,workspace);
            Existing existing=one(c,"SELECT create_hash,deleted_at IS NOT NULL AS deleted FROM states WHERE workspace_id=? AND state_id=?",
                row->new Existing(row.getBytes("create_hash"),row.getBoolean("deleted")),workspace,id);
            if(existing!=null) {
                require(!existing.deleted() && existing.hash()!=null,"State ID unavailable");
                requireHash(existing.hash(),values.fields());
                return getState(c,workspace,id);
            }
            int active=one(c,"SELECT COUNT(*) FROM states WHERE workspace_id=? AND NOT is_core AND deleted_at IS NULL",row->row.getInt(1),workspace);
            int total=one(c,"SELECT COUNT(*) FROM states WHERE workspace_id=? AND NOT is_core",row->row.getInt(1),workspace);
            if(active>=12 || total>=100) throw Status.RESOURCE_EXHAUSTED.withDescription("Custom state limit reached").asRuntimeException();
            uniqueName(c,workspace,id,values.name());
            execute(c,"""
                INSERT INTO states(workspace_id,state_id,name,colour,action_key,destination_kind,is_core,chat_eligible,email_eligible,create_hash)
                VALUES (?,?,?,?,?,?,FALSE,?,?,?)
                """,workspace,id,values.name(),values.colour(),action(values.destination()),values.destination(),
                values.chat(),values.email(),digest(values.fields()));
            event(c,workspace,id,"settings",1,"SETTINGS_STATE_CREATED");
            return getState(c,workspace,id);
        });
    }

    StateDefinition update(String session,UpdateStateRequest r) {
        UUID id=parseId(r.getStateId());
        Values values=values(r.getName(),r.getColour(),r.getChatEligible(),r.getEmailEligible(),r.getDestination());
        return db.tx(c->{
            UUID workspace=require(c,session,OFFICE).workspace();
            lockWorkspace(c,workspace);
            StateDefinition before=getState(c,workspace,id);
            require(!before.getCore(),"Core states cannot be changed");
            boolean same=values.equals(Values.from(before));
            if(same && r.getExpectedVersion()>=1 && (r.getExpectedVersion()==before.getVersion() || r.getExpectedVersion()==before.getVersion()-1)) return before;
            version(r.getExpectedVersion(),before.getVersion());
            uniqueName(c,workspace,id,values.name());

            List<Affected> affected=affected(c,workspace,id);
            execute(c,"""
                UPDATE states SET name=?,colour=?,action_key=?,destination_kind=?,chat_eligible=?,email_eligible=?,version=version+1
                WHERE workspace_id=? AND state_id=?
                """,values.name(),values.colour(),action(values.destination()),values.destination(),values.chat(),values.email(),workspace,id);
            boolean chatImproved=false,emailImproved=false;
            for(Affected a:affected) {
                UUID birb=parseId(a.birb().getId());
                if(!before.getDestination().equals(values.destination())) {
                    PresenceStore.applyState(c,workspace,birb,a.birb(),id,"BIRB_STATE_DEFINITION_CHANGED",false,tickets);
                } else {
                    execute(c,"UPDATE birbs SET version=version+1 WHERE workspace_id=? AND birb_id=?",workspace,birb);
                    tickets.releaseIneligibleOffers(c,workspace,birb);
                    event(c,workspace,birb,"birb",a.birb().getVersion()+1,"BIRB_STATE_DEFINITION_CHANGED");
                }
                // Compare against pre-edit capabilities; the state row now contains the new eligibility.
                OfferRetry.Eligibility after=OfferRetry.eligibility(c,workspace,birb);
                Birb updated=OfficeStore.birb(c,workspace,birb);
                chatImproved|=!a.eligible().chat() && after.chat() && updated.getChatUsed()<updated.getChatMax();
                emailImproved|=!a.eligible().email() && after.email() && updated.getEmailUsed()<updated.getEmailMax();
            }
            if(chatImproved)OfferRetry.eligibilityImproved(c,workspace,"CHAT");
            if(emailImproved)OfferRetry.eligibilityImproved(c,workspace,"EMAIL");
            event(c,workspace,id,"settings",before.getVersion()+1,"SETTINGS_STATE_UPDATED");
            return getState(c,workspace,id);
        });
    }

    OfficeSettings delete(String session,DeleteStateRequest r) {
        UUID id=parseId(r.getStateId());
        return db.tx(c->{
            UUID workspace=require(c,session,OFFICE).workspace();
            lockWorkspace(c,workspace);
            Existing existing=exists(one(c,"SELECT create_hash,deleted_at IS NOT NULL AS deleted FROM states WHERE workspace_id=? AND state_id=?",
                row->new Existing(row.getBytes("create_hash"),row.getBoolean("deleted")),workspace,id),"State not found");
            if(existing.deleted())return snapshot(c,workspace);
            StateDefinition before=getState(c,workspace,id);
            require(!before.getCore(),"Core states cannot be deleted");
            version(r.getExpectedVersion(),before.getVersion());
            UUID offline=OfficeStore.stateId(c,workspace,"OFFLINE");
            for(Affected a:affected(c,workspace,id))
                PresenceStore.applyState(c,workspace,parseId(a.birb().getId()),a.birb(),offline,
                    "BIRB_STATE_DEFINITION_CHANGED",false,tickets);

            PolicySettings policy=policy(c,workspace);
            int changed=execute(c,"""
                UPDATE policies SET idle_state_id=IF(idle_state_id=?, ?, idle_state_id),
                    disconnect_state_id=IF(disconnect_state_id=?, ?, disconnect_state_id),version=version+1
                WHERE workspace_id=? AND (idle_state_id=? OR disconnect_state_id=?)
                """,id,offline,id,offline,workspace,id,id);
            if(changed==1)event(c,workspace,workspace,"settings",policy.getVersion()+1,"SETTINGS_POLICIES_UPDATED");
            execute(c,"UPDATE states SET deleted_at=UTC_TIMESTAMP(3),version=version+1 WHERE workspace_id=? AND state_id=?",workspace,id);
            event(c,workspace,id,"settings",before.getVersion()+1,"SETTINGS_STATE_DELETED");
            return snapshot(c,workspace);
        });
    }

    PolicySettings updatePolicies(String session,UpdatePoliciesRequest r) {
        int chat=range(r.getChatLimit(),20,"Chat limit"), email=range(r.getEmailLimit(),20,"Email limit");
        int idle=range(r.getIdleSeconds(),86_400,"Idle timeout"), disconnect=range(r.getDisconnectSeconds(),86_400,"Disconnect timeout");
        return db.tx(c->{
            UUID workspace=require(c,session,OFFICE).workspace();
            lockWorkspace(c,workspace);
            UUID idleState=target(c,workspace,r.getIdleStateId()),disconnectState=target(c,workspace,r.getDisconnectStateId());
            PolicySettings before=policy(c,workspace);
            boolean convert=r.hasConvertEnabled()?r.getConvertEnabled():before.getConvertEnabled();
            String endMode=r.hasEndChatMode()?choice(r.getEndChatMode(),Set.of("CLOSE","CONVERT"),"end chat mode"):before.getEndChatMode();
            if(!convert&&endMode.equals("CONVERT")) {
                if(r.hasEndChatMode())throw Status.INVALID_ARGUMENT.withDescription("Enable conversion before selecting Convert on end chat").asRuntimeException();
                endMode="CLOSE";
            }
            boolean same=chat==before.getChatLimit() && email==before.getEmailLimit() && idle==before.getIdleSeconds()
                && disconnect==before.getDisconnectSeconds() && idleState.toString().equals(before.getIdleStateId())
                && disconnectState.toString().equals(before.getDisconnectStateId())
                && convert==before.getConvertEnabled() && endMode.equals(before.getEndChatMode());
            if(same && r.getExpectedVersion()>=1 && (r.getExpectedVersion()==before.getVersion() || r.getExpectedVersion()==before.getVersion()-1)) return before;
            version(r.getExpectedVersion(),before.getVersion());
            Integer busy=one(c,"""
                SELECT 1 FROM channel_capacity WHERE workspace_id=?
                    AND ((channel='CHAT' AND used>?) OR (channel='EMAIL' AND used>?)) LIMIT 1
                """,row->row.getInt(1),workspace,chat,email);
            require(busy==null,"Capacity cannot be below existing reservations");
            execute(c,"""
                UPDATE policies SET chat_limit=?,email_limit=?,idle_seconds=?,disconnect_seconds=?,
                    idle_state_id=?,disconnect_state_id=?,convert_enabled=?,end_chat_mode=?,version=version+1 WHERE workspace_id=?
                """,chat,email,idle,disconnect,idleState,disconnectState,convert,endMode,workspace);
            execute(c,"UPDATE channel_capacity SET max_slots=IF(channel='CHAT',?,?) WHERE workspace_id=?",chat,email,workspace);
            if(idle==0)execute(c,"UPDATE birb_sessions SET idle_due_at=NULL WHERE workspace_id=?",workspace);
            if(disconnect==0)execute(c,"UPDATE birb_sessions SET disconnect_due_at=NULL WHERE workspace_id=?",workspace);
            if(chat>before.getChatLimit() && hasFreeEligible(c,workspace,"CHAT"))OfferRetry.eligibilityImproved(c,workspace,"CHAT");
            if(email>before.getEmailLimit() && hasFreeEligible(c,workspace,"EMAIL"))OfferRetry.eligibilityImproved(c,workspace,"EMAIL");
            event(c,workspace,workspace,"settings",before.getVersion()+1,"SETTINGS_POLICIES_UPDATED");
            return policy(c,workspace);
        });
    }

    AppearanceSettings updateAppearance(String session,UpdateAppearanceRequest r) {
        String theme=choice(r.getTheme(),Set.of("LIGHT","BRIGHT","DARK"),"theme");
        if(!r.getAccentColor().matches("#[0-9a-fA-F]{6}"))
            throw Status.INVALID_ARGUMENT.withDescription("Accent colour must be #RRGGBB").asRuntimeException();
        String accent=r.getAccentColor().toUpperCase(Locale.ROOT);
        return db.tx(c->{
            UUID workspace=require(c,session,OFFICE).workspace();
            lockWorkspace(c,workspace);
            AppearanceSettings before=appearance(c,workspace);
            version(r.getExpectedVersion(),before.getVersion());
            if(theme.equals(before.getTheme()) && accent.equals(before.getAccentColor()))return before;
            execute(c,"UPDATE appearance SET theme=?,accent_color=?,version=version+1 WHERE workspace_id=?",
                theme,accent,workspace);
            event(c,workspace,workspace,"settings",before.getVersion()+1,"SETTINGS_APPEARANCE_UPDATED");
            return appearance(c,workspace);
        });
    }

    private static AppearanceSettings appearance(Connection c,UUID workspace) throws SQLException {
        return exists(one(c,"SELECT theme,accent_color,version FROM appearance WHERE workspace_id=?",
            row->AppearanceSettings.newBuilder().setTheme(row.getString("theme"))
                .setAccentColor(row.getString("accent_color")).setVersion(row.getLong("version")).build(),workspace),
            "Appearance unavailable");
    }

    static String normalizeName(String input) {
        String name=input.strip().toUpperCase(Locale.ROOT).replaceAll("[ _-]+","_");
        if(!name.matches("[A-Z][A-Z0-9_]{0,39}"))
            throw Status.INVALID_ARGUMENT.withDescription("State name must be 1–40 letters, numbers or separated words").asRuntimeException();
        return name;
    }

    private static Values values(String name,String colour,boolean chat,boolean email,String destination) {
        if(!colour.matches("#[0-9a-fA-F]{6}"))
            throw Status.INVALID_ARGUMENT.withDescription("State colour must be #RRGGBB").asRuntimeException();
        return new Values(normalizeName(name),colour.toUpperCase(Locale.ROOT),chat,email,choice(destination,DESTINATIONS,"destination"));
    }

    private static int range(int value,int max,String label) {
        if(value<0||value>max)throw Status.INVALID_ARGUMENT.withDescription(label+" must be 0–"+max).asRuntimeException();
        return value;
    }

    private static void uniqueName(Connection c,UUID workspace,UUID id,String name) throws SQLException {
        UUID existing=one(c,"SELECT state_id FROM states WHERE workspace_id=? AND active_name=?",
            row->uuid(row,"state_id"),workspace,name);
        if(existing!=null&&!existing.equals(id))
            throw Status.ALREADY_EXISTS.withDescription("State name already exists").asRuntimeException();
    }

    private static UUID target(Connection c,UUID workspace,String target) throws SQLException {
        if(target.isBlank())return OfficeStore.stateId(c,workspace,"OFFLINE");
        UUID id=parseId(target);
        getState(c,workspace,id); // checks active state and workspace
        return id;
    }

    private static boolean hasFreeEligible(Connection c,UUID workspace,String channel) throws SQLException {
        return one(c,"""
            SELECT 1 FROM channel_capacity cc JOIN birbs b ON b.workspace_id=cc.workspace_id AND b.birb_id=cc.birb_id
            JOIN states s ON s.workspace_id=b.workspace_id AND s.state_id=b.state_id
            JOIN birb_sessions bs ON bs.workspace_id=b.workspace_id AND bs.birb_id=b.birb_id
            WHERE cc.workspace_id=? AND cc.channel=? AND cc.used<cc.max_slots AND b.deleted_at IS NULL AND s.deleted_at IS NULL
            AND ((?='CHAT' AND s.chat_eligible AND bs.connected) OR (?='EMAIL' AND s.email_eligible)) LIMIT 1
            """,row->row.getInt(1),workspace,channel,channel,channel)!=null;
    }

    private static List<Affected> affected(Connection c,UUID workspace,UUID state) throws SQLException {
        List<UUID> ids=list(c,"SELECT birb_id FROM birbs WHERE workspace_id=? AND state_id=? AND deleted_at IS NULL",
            row->uuid(row,"birb_id"),workspace,state);
        List<Affected> result=new java.util.ArrayList<>();
        for(UUID id:ids)result.add(new Affected(OfficeStore.birb(c,workspace,id),OfferRetry.eligibility(c,workspace,id)));
        return result;
    }

    private static StateDefinition getState(Connection c,UUID workspace,UUID state) throws SQLException {
        return exists(one(c,STATES+" AND state_id=?",SettingsStore::state,workspace,state),"State not found");
    }

    private static StateDefinition state(ResultSet r) throws SQLException {
        return StateDefinition.newBuilder().setId(id(r,"state_id")).setName(r.getString("name")).setColour(r.getString("colour"))
            .setCore(r.getBoolean("is_core")).setChatEligible(r.getBoolean("chat_eligible")).setEmailEligible(r.getBoolean("email_eligible"))
            .setDestination(r.getString("destination_kind")).setVersion(r.getLong("version")).build();
    }

    private static PolicySettings policy(Connection c,UUID workspace) throws SQLException {
        String offline=OfficeStore.stateId(c,workspace,"OFFLINE").toString();
        return exists(one(c,"""
            SELECT p.chat_limit,p.email_limit,COALESCE(p.idle_seconds,600) AS idle_seconds,
                COALESCE(p.disconnect_seconds,30) AS disconnect_seconds,i.state_id AS idle_state_id,
                d.state_id AS disconnect_state_id,p.version,p.convert_enabled,p.end_chat_mode
            FROM policies p LEFT JOIN states i ON i.workspace_id=p.workspace_id AND i.state_id=p.idle_state_id AND i.deleted_at IS NULL
            LEFT JOIN states d ON d.workspace_id=p.workspace_id AND d.state_id=p.disconnect_state_id AND d.deleted_at IS NULL
            WHERE p.workspace_id=?
            """,r->PolicySettings.newBuilder().setChatLimit(r.getInt("chat_limit")).setEmailLimit(r.getInt("email_limit"))
                .setIdleSeconds(r.getInt("idle_seconds")).setDisconnectSeconds(r.getInt("disconnect_seconds"))
                .setIdleStateId(r.getBytes("idle_state_id")==null?offline:id(r,"idle_state_id"))
                .setDisconnectStateId(r.getBytes("disconnect_state_id")==null?offline:id(r,"disconnect_state_id"))
                .setVersion(r.getLong("version")).setConvertEnabled(r.getBoolean("convert_enabled"))
                .setEndChatMode(r.getString("end_chat_mode")).build(),workspace),"Settings unavailable");
    }

    private static String action(String destination) {
        return switch(destination){case "DESK"->"WORK";case "COFFEE"->"BREAK";case "SOFA"->"REST";
            case "MUAY_THAI"->"TRAIN";case "TABLE_TENNIS"->"PLAY_PING_PONG";default->"PLAY";};
    }

    private record Values(String name,String colour,boolean chat,boolean email,String destination) {
        String[] fields(){return new String[]{name,colour,Boolean.toString(chat),Boolean.toString(email),destination};}
        static Values from(StateDefinition state){return new Values(state.getName(),state.getColour(),state.getChatEligible(),
            state.getEmailEligible(),state.getDestination());}
    }
    private record Existing(byte[] hash,boolean deleted) {}
    private record Affected(Birb birb,OfferRetry.Eligibility eligible) {}
}
