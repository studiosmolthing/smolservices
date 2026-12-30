package com.tinyceo.gateway;

import com.tinyceo.contracts.Birb;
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
        var ticket = Ticket.newBuilder().setId("ticket-1").setVersion(1).build();
        var schema = schema("tinyceo.v1.TicketRpc/CreateTicket", CUSTOMER, ticket);
        var result = schema.execute(request("""
            mutation {
              createTicket(ticketId:"ticket-1", firstMessageId:"message-1", channel:"CHAT",
                customerName:"Guest",customerEmail:"guest@example.test",subject:"Seeds",
                message:"Help") { id version messages { id } }
            }
            """, OFFICE, CUSTOMER));
        assertTrue(result.getErrors().isEmpty(), result.getErrors().toString());
        assertEquals(Map.of("createTicket", Map.of("id", "ticket-1", "version", "1", "messages", List.of())), result.getData());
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
    }

    private static ExecutionInput request(String query, String office, String customer) {
        return ExecutionInput.newExecutionInput().query(query)
            .graphQLContext(Map.of("credentials", new GatewayMain.Credentials(office, customer))).build();
    }

    /** Fake transport: verifies the generated unary method name and outgoing session metadata. */
    private static GraphQL schema(String expectedMethod, String expectedToken, Object response) throws Exception {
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
                    }
                    @Override public void request(int count) {}
                    @Override public void cancel(String message, Throwable cause) {}
                    @Override public void sendMessage(ReqT request) {}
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
