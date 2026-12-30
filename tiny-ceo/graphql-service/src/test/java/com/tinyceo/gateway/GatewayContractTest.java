package com.tinyceo.gateway;

import com.tinyceo.contracts.Birb;
import com.tinyceo.contracts.ChatMessage;
import com.tinyceo.contracts.AppearanceSettings;
import com.tinyceo.contracts.UpdateAppearanceRequest;
import com.tinyceo.contracts.BirbRemoval;
import com.tinyceo.contracts.RemoveBirbRequest;
import com.tinyceo.contracts.CustomerReplyRequest;
import com.tinyceo.contracts.CustomerTicketRequest;
import com.tinyceo.contracts.CustomerTicketResult;
import com.tinyceo.contracts.CloseRequest;
import com.tinyceo.contracts.EndChatRequest;
import com.tinyceo.contracts.CreateStateRequest;
import com.tinyceo.contracts.UpdatePoliciesRequest;
import com.tinyceo.contracts.StateDefinition;
import com.tinyceo.contracts.PolicySettings;
import com.tinyceo.contracts.OfficeSettings;
import com.tinyceo.contracts.DeskPresenceRequest;
import com.tinyceo.contracts.LaptopConnectionRequest;
import com.tinyceo.contracts.Snapshot;
import com.tinyceo.contracts.Ticket;
import graphql.ExecutionInput;
import graphql.GraphQL;
import io.grpc.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

final class GatewayContractTest {
    private static final String OFFICE = "O".repeat(43);
    private static final String CUSTOMER = "C".repeat(43);

    @Test
    void readsOfficeWithOfficeSessionAndKeepsDefaultsAndLongVersion() throws Exception {
        var snapshot = Snapshot.newBuilder()
            .addBirbs(Birb.newBuilder().setId("birb-1").setVersion(Long.MAX_VALUE)).build();
        var schema = schema("tinyceo.v1.OfficeRpc/GetOffice", OFFICE, snapshot);
        var result = schema.execute(request("{ office { birbs { id chatUsed version } tickets { id } } }", OFFICE, CUSTOMER));
        assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
        assertEquals(Map.of("office", Map.of(
            "birbs", List.of(Map.of("id", "birb-1", "chatUsed", 0, "version", Long.toString(Long.MAX_VALUE))),
            "tickets", List.of())), result.getData());
    }

    @Test
    void createsTicketUsingCustomerSessionNotOfficeSession() throws Exception {
        var ticket = Ticket.newBuilder().setId("ticket-1").setVersion(1).setRetryPaused(true)
            .addMessages(ChatMessage.newBuilder().setId("message-1").setCreatedAt("2026-12-31T05:15:00.123Z")).build();
        var schema = schema("tinyceo.v1.TicketRpc/CreateTicket", CUSTOMER, ticket);
        var result = schema.execute(request("""
            mutation {
              createTicket(ticketId:"ticket-1", firstMessageId:"message-1", channel:"CHAT",
                customerName:"Guest",customerEmail:"guest@example.test",subject:"Seeds",
                message:"Help") { id version retryPaused messages { id createdAt } }
            }
            """, OFFICE, CUSTOMER));
        assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
        assertEquals(Map.of("createTicket", Map.of("id", "ticket-1", "version", "1", "retryPaused", true, "messages",
            List.of(Map.of("id","message-1","createdAt","2026-12-31T05:15:00.123Z")))), result.getData());
    }

    @Test
    void presenceMutationsUseOfficeSessionAndMapDeadlines() throws Exception {
        var birb=Birb.newBuilder().setId("birb-1").setVersion(2).setAtDesk(false)
            .setIdleDueAt("2026-12-31T01:00:00Z").build();
        var deskRequest=DeskPresenceRequest.newBuilder().setBirbId("birb-1").setAtDesk(false).setExpectedVersion(1).build();
        var desk=schema("tinyceo.v1.OfficeRpc/SetAtDesk",OFFICE,birb,deskRequest);
        var deskResult=desk.execute(request("""
            mutation { setAtDesk(birbId:"birb-1",atDesk:false,version:"1") { id atDesk idleDueAt } }
            """,OFFICE,CUSTOMER));
        assertTrue(deskResult.getErrors().isEmpty(),deskResult.getErrors().toString());
        assertEquals(Map.of("setAtDesk",Map.of("id","birb-1","atDesk",false,"idleDueAt","2026-12-31T01:00:00Z")),
            deskResult.getData());
        var connectionRequest=LaptopConnectionRequest.newBuilder().setBirbId("birb-1").setConnected(true).setExpectedVersion(2).build();
        var laptop=schema("tinyceo.v1.OfficeRpc/SetLaptopConnection",OFFICE,birb.toBuilder().setConnected(true).setVersion(3).build(),connectionRequest);
        var laptopResult=laptop.execute(request("""
            mutation { setLaptopConnection(birbId:"birb-1",connected:true,version:"2") { connected version } }
            """,OFFICE,CUSTOMER));
        assertTrue(laptopResult.getErrors().isEmpty(),laptopResult.getErrors().toString());
        assertEquals(Map.of("setLaptopConnection",Map.of("connected",true,"version","3")),laptopResult.getData());
    }

    @Test
    void settingsQueriesAndMutationsUseOfficeSessionAndKeepVersions() throws Exception {
        var state=StateDefinition.newBuilder().setId("state-1").setName("SLEEPING").setColour("#829BB5")
            .setEmailEligible(true).setDestination("SOFA").setVersion(2).build();
        var settings=OfficeSettings.newBuilder().addStates(state).setPolicies(PolicySettings.newBuilder()
            .setChatLimit(5).setEmailLimit(5).setIdleSeconds(600).setDisconnectSeconds(30).setVersion(1)).build();
        var snapshot=Snapshot.newBuilder().setSettings(settings).build();
        var query=schema("tinyceo.v1.OfficeRpc/GetOffice",OFFICE,snapshot);
        var queried=query.execute(request("{ office { settings { states { id emailEligible core } policies { chatLimit version } } } }",OFFICE,CUSTOMER));
        assertTrue(queried.getErrors().isEmpty(),queried.getErrors().toString());
        assertEquals(Map.of("office",Map.of("settings",Map.of("states",List.of(Map.of("id","state-1","emailEligible",true,"core",false)),
            "policies",Map.of("chatLimit",5,"version","1")))),queried.getData());

        var createRequest=CreateStateRequest.newBuilder().setStateId("state-1").setName("Sleeping")
            .setColour("#829BB5").setEmailEligible(true).setDestination("SOFA").build();
        var create=schema("tinyceo.v1.OfficeRpc/CreateState",OFFICE,state,createRequest);
        var created=create.execute(request("""
            mutation { createState(stateId:"state-1",name:"Sleeping",colour:"#829BB5",chatEligible:false,emailEligible:true,destination:"SOFA") { id version } }
            """,OFFICE,CUSTOMER));
        assertTrue(created.getErrors().isEmpty(),created.getErrors().toString());
        assertEquals(Map.of("createState",Map.of("id","state-1","version","2")),created.getData());

        var policyRequest=UpdatePoliciesRequest.newBuilder().setChatLimit(3).setEmailLimit(5).setIdleSeconds(600)
            .setDisconnectSeconds(0).setIdleStateId("state-1").setDisconnectStateId("").setExpectedVersion(1).build();
        var policy=schema("tinyceo.v1.OfficeRpc/UpdatePolicies",OFFICE,settings.getPolicies().toBuilder().setChatLimit(3)
            .setDisconnectSeconds(0).setVersion(2).build(),policyRequest);
        var updated=policy.execute(request("""
            mutation { updatePolicies(chatLimit:3,emailLimit:5,idleSeconds:600,disconnectSeconds:0,
                idleStateId:"state-1",disconnectStateId:"",version:"1") { chatLimit disconnectSeconds version } }
            """,OFFICE,CUSTOMER));
        assertTrue(updated.getErrors().isEmpty(),updated.getErrors().toString());
        assertEquals(Map.of("updatePolicies",Map.of("chatLimit",3,"disconnectSeconds",0,"version","2")),updated.getData());
    }

    @Test
    void appearanceUsesOfficeSessionAndDecimalVersion() throws Exception {
        var saved=AppearanceSettings.newBuilder().setTheme("DARK").setAccentColor("#829BB5").setVersion(2).build();
        var snapshot=Snapshot.newBuilder().setSettings(OfficeSettings.newBuilder().setAppearance(saved)).build();
        var query=schema("tinyceo.v1.OfficeRpc/GetOffice",OFFICE,snapshot);
        var queried=query.execute(request("{ office { settings { appearance { theme accentColor version } } } }",OFFICE,CUSTOMER));
        assertTrue(queried.getErrors().isEmpty(),queried.getErrors().toString());
        var expected=Map.of("theme","DARK","accentColor","#829BB5","version","2");
        assertEquals(Map.of("office",Map.of("settings",Map.of("appearance",expected))),queried.getData());
        var update=schema("tinyceo.v1.OfficeRpc/UpdateAppearance",OFFICE,saved,
            UpdateAppearanceRequest.newBuilder().setTheme("DARK").setAccentColor("#829BB5").setExpectedVersion(1).build());
        var result=update.execute(request("""
            mutation { updateAppearance(theme:"DARK",accentColor:"#829BB5",version:"1") { theme accentColor version } }
            """,OFFICE,CUSTOMER));
        assertTrue(result.getErrors().isEmpty(),result.getErrors().toString());
        assertEquals(Map.of("updateAppearance",expected),result.getData());
    }

    @Test
    void lifecycleCommandsKeepCustomerAndOfficeSessionsSeparate() throws Exception {
        var removed=BirbRemoval.newBuilder().setId("birb-1").setVersion(2).build();
        var remove=schema("tinyceo.v1.OfficeRpc/RemoveBirb",OFFICE,removed,
            RemoveBirbRequest.newBuilder().setBirbId("birb-1").setExpectedVersion(1).build());
        var deleteResult=remove.execute(request("""
            mutation { removeBirb(birbId:"birb-1",version:"1") { id version } }
            """,OFFICE,CUSTOMER));
        assertTrue(deleteResult.getErrors().isEmpty(),deleteResult.getErrors().toString());
        assertEquals(Map.of("removeBirb",Map.of("id","birb-1","version","2")),deleteResult.getData());

        var ticket=Ticket.newBuilder().setId("ticket-1").setVersion(2).setChannel("EMAIL").build();
        var reply=schema("tinyceo.v1.TicketRpc/CustomerReply",CUSTOMER,ticket,
            CustomerReplyRequest.newBuilder().setTicketId("ticket-1").setMessageId("message-2").setBody("Hi").build());
        var replied=reply.execute(request("""
            mutation { customerReply(ticketId:"ticket-1",messageId:"message-2",body:"Hi") { id version } }
            """,OFFICE,CUSTOMER));
        assertTrue(replied.getErrors().isEmpty(),replied.getErrors().toString());
        var end=schema("tinyceo.v1.TicketRpc/EndChat",CUSTOMER,ticket,EndChatRequest.newBuilder().setTicketId("ticket-1")
            .setExpectedVersion(1).setExpectedPolicyVersion(7).build());
        var ended=end.execute(request("""
            mutation { endChat(ticketId:"ticket-1",version:"1",expectedPolicyVersion:"7") { channel } }
            """,OFFICE,CUSTOMER));
        assertTrue(ended.getErrors().isEmpty(),ended.getErrors().toString());
        var convert=schema("tinyceo.v1.TicketRpc/Convert",OFFICE,ticket,CloseRequest.newBuilder().setTicketId("ticket-1").setExpectedVersion(1).build());
        var converted=convert.execute(request("""
            mutation { convertTicket(ticketId:"ticket-1",version:"1") { channel } }
            """,OFFICE,CUSTOMER));
        assertTrue(converted.getErrors().isEmpty(),converted.getErrors().toString());
    }

    @Test
    void customerTicketLookupUsesBothRolesAndReturnsNullForUnavailableTicket() throws Exception {
        var request=CustomerTicketRequest.newBuilder().setTicketId("ticket-1").build();
        var result=CustomerTicketResult.newBuilder().setTicket(Ticket.newBuilder().setId("ticket-1")).build();
        var query="{ customerTicket(ticketId:\"ticket-1\") { id } }";
        var found=schema("tinyceo.v1.TicketRpc/GetCustomerTicket",CUSTOMER,result,request)
            .execute(request(query,OFFICE,CUSTOMER));
        assertTrue(found.getErrors().isEmpty(),found.getErrors().toString());
        assertEquals(Map.of("customerTicket",Map.of("id","ticket-1")),found.getData());
        var missing=schema("tinyceo.v1.TicketRpc/GetCustomerTicket",CUSTOMER,CustomerTicketResult.getDefaultInstance(),request)
            .execute(request(query,OFFICE,CUSTOMER));
        assertTrue(missing.getErrors().isEmpty(),missing.getErrors().toString());
        Map<String,Object> data=missing.getData();
        assertTrue(data.containsKey("customerTicket"));assertNull(data.get("customerTicket"));
        var noCall=schema("must-not-call","must-not-send",null);
        assertFalse(noCall.execute(request(query,OFFICE,null)).getErrors().isEmpty());
        assertFalse(noCall.execute(request(query,null,CUSTOMER)).getErrors().isEmpty());
    }

    @Test
    void rejectsMissingOrWrongScopeWithoutCallingPlatform() throws Exception {
        var schema = schema("must-not-call", "must-not-send", null);
        var noOffice = schema.execute(request("{ office { birbs { id } } }", null, CUSTOMER));
        assertFalse(noOffice.getErrors().isEmpty());
        var noCustomer = schema.execute(request("""
            mutation { createTicket(ticketId:"1", firstMessageId:"2", channel:"CHAT",
                customerName:"Guest",customerEmail:"guest@example.test",subject:"Seeds",message:"Help"){id} }
            """, OFFICE, null));
        assertFalse(noCustomer.getErrors().isEmpty());
        var missingPolicyVersion=schema.execute(request("""
            mutation { endChat(ticketId:"ticket-1",version:"1") { id } }
            """,OFFICE,CUSTOMER));
        assertFalse(missingPolicyVersion.getErrors().isEmpty());
    }

    private static ExecutionInput request(String query, String office, String customer) {
        return ExecutionInput.newExecutionInput().query(query)
            .graphQLContext(Map.of("credentials", new GatewayMain.Credentials(office, customer))).build();
    }

    /** Fake transport: verifies the generated unary method name and outgoing session metadata. */
    private static GraphQL schema(String expectedMethod, String expectedToken, Object response) throws Exception {
        return schema(expectedMethod,expectedToken,response,null);
    }

    private static GraphQL schema(String expectedMethod,String expectedToken,Object response,Object expectedRequest) throws Exception {
        Channel channel = new Channel() {
            @Override public String authority() { return "test"; }

            @Override
            public <ReqT, RespT> ClientCall<ReqT, RespT> newCall(
                MethodDescriptor<ReqT, RespT> method, CallOptions callOptions
            ) {
                assertEquals(expectedMethod, method.getFullMethodName());
                return new ClientCall<>() {
                    private Listener<RespT> listener;
                    @Override public void start(Listener<RespT> listener, Metadata headers) {
                        this.listener = listener;
                        assertEquals(expectedToken, headers.get(Metadata.Key.of("x-tiny-session", Metadata.ASCII_STRING_MARSHALLER)));
                        if(expectedMethod.endsWith("/GetCustomerTicket"))assertEquals(OFFICE,
                            headers.get(Metadata.Key.of("x-tiny-office-session",Metadata.ASCII_STRING_MARSHALLER)));
                    }
                    @Override public void request(int count) {}
                    @Override public void cancel(String message, Throwable cause) {}
                    @Override public void sendMessage(ReqT request) {
                        if(expectedRequest!=null) assertEquals(expectedRequest,request);
                    }
                    @SuppressWarnings("unchecked")
                    @Override public void halfClose() {
                        listener.onHeaders(new Metadata());
                        listener.onMessage((RespT) response);
                        listener.onClose(Status.OK, new Metadata());
                    }
                };
            }
        };
        return GatewayMain.createGraphQL(new PlatformResolvers(channel));
    }
}
