package com.tinyceo.gateway;

import com.tinyceo.contracts.*;
import graphql.GraphqlErrorBuilder;
import graphql.execution.DataFetcherResult;
import graphql.schema.DataFetcher;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.TypeRuntimeWiring;
import io.grpc.Channel;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

final class PlatformResolvers {
    private static final Metadata.Key<String> SESSION = Metadata.Key.of("x-tiny-session", Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> OFFICE_SESSION = Metadata.Key.of("x-tiny-office-session",Metadata.ASCII_STRING_MARSHALLER);
    private final Channel channel;

    PlatformResolvers(Channel channel) {
        this.channel = channel;
    }

    RuntimeWiring wiring() {
        return RuntimeWiring.newRuntimeWiring()
            .type(TypeRuntimeWiring.newTypeWiring("Query")
                .dataFetcher("office", protect(false, e -> snapshot(office(e).getOffice(Empty.getDefaultInstance()))))
                .dataFetcher("customerTicket",protect(true,this::customerTicket)))
            .type(TypeRuntimeWiring.newTypeWiring("Mutation")
                .dataFetcher("recruitBirb", protect(false, e -> birb(office(e).recruitBirb(
                    RecruitRequest.newBuilder().setBirbId(arg(e, "birbId"))
                        .setName(arg(e, "name")).setSpecies(arg(e, "species"))
                        .setColour(arg(e, "colour")).build()))))
                .dataFetcher("editBirb", protect(false,e->birb(office(e).editBirb(EditBirbRequest.newBuilder()
                    .setBirbId(arg(e,"birbId")).setName(arg(e,"name")).setSpecies(arg(e,"species"))
                    .setColour(arg(e,"colour")).setExpectedVersion(version(e)).build()))))
                .dataFetcher("removeBirb", protect(false,e->removal(office(e).removeBirb(RemoveBirbRequest.newBuilder()
                    .setBirbId(arg(e,"birbId")).setExpectedVersion(version(e)).build()))))
                .dataFetcher("changeBirbState", protect(false, e -> birb(office(e).changeState(
                    StateRequest.newBuilder().setBirbId(arg(e, "birbId"))
                        .setState(arg(e, "state")).setExpectedVersion(version(e)).build()))))
                .dataFetcher("setLaptopConnection", protect(false, e -> birb(office(e).setLaptopConnection(
                    LaptopConnectionRequest.newBuilder().setBirbId(arg(e, "birbId"))
                        .setConnected(e.getArgument("connected")).setExpectedVersion(version(e)).build()))))
                .dataFetcher("setAtDesk", protect(false, e -> birb(office(e).setAtDesk(
                    DeskPresenceRequest.newBuilder().setBirbId(arg(e, "birbId"))
                        .setAtDesk(e.getArgument("atDesk")).setExpectedVersion(version(e)).build()))))
                .dataFetcher("createState", protect(false, e -> state(office(e).createState(
                    CreateStateRequest.newBuilder().setStateId(arg(e,"stateId")).setName(arg(e,"name"))
                        .setColour(arg(e,"colour")).setChatEligible(e.getArgument("chatEligible"))
                        .setEmailEligible(e.getArgument("emailEligible")).setDestination(arg(e,"destination")).build()))))
                .dataFetcher("updateState", protect(false, e -> state(office(e).updateState(
                    UpdateStateRequest.newBuilder().setStateId(arg(e,"stateId")).setName(arg(e,"name"))
                        .setColour(arg(e,"colour")).setChatEligible(e.getArgument("chatEligible"))
                        .setEmailEligible(e.getArgument("emailEligible")).setDestination(arg(e,"destination"))
                        .setExpectedVersion(version(e)).build()))))
                .dataFetcher("deleteState", protect(false, e -> settings(office(e).deleteState(
                    DeleteStateRequest.newBuilder().setStateId(arg(e,"stateId")).setExpectedVersion(version(e)).build()))))
                .dataFetcher("updateAppearance",protect(false,e->appearance(office(e).updateAppearance(
                    UpdateAppearanceRequest.newBuilder().setTheme(arg(e,"theme")).setAccentColor(arg(e,"accentColor"))
                        .setExpectedVersion(version(e)).build()))))
                .dataFetcher("updatePolicies", protect(false, e -> policy(office(e).updatePolicies(policyRequest(e)))))
                .dataFetcher("createTicket", protect(true, e -> ticket(tickets(e, true).createTicket(
                    TicketRequest.newBuilder().setTicketId(arg(e, "ticketId")).setFirstMessageId(arg(e, "firstMessageId"))
                        .setChannel(arg(e, "channel")).setCustomerName(arg(e, "customerName"))
                        .setCustomerEmail(arg(e, "customerEmail")).setSubject(arg(e, "subject"))
                        .setMessage(arg(e, "message")).build()))))
                .dataFetcher("reply", protect(false, e -> ticket(tickets(e, false).reply(
                    ReplyRequest.newBuilder().setTicketId(arg(e, "ticketId")).setMessageId(arg(e, "messageId"))
                        .setBirbId(arg(e, "birbId")).setBody(arg(e, "body")).build()))))
                .dataFetcher("customerReply", protect(true,e->ticket(tickets(e,true).customerReply(CustomerReplyRequest.newBuilder()
                    .setTicketId(arg(e,"ticketId")).setMessageId(arg(e,"messageId")).setBody(arg(e,"body")).build()))))
                .dataFetcher("endChat", protect(true,e->ticket(tickets(e,true).endChat(EndChatRequest.newBuilder()
                    .setTicketId(arg(e,"ticketId")).setExpectedVersion(version(e))
                    .setExpectedPolicyVersion(version(e,"expectedPolicyVersion")).build()))))
                .dataFetcher("convertTicket", protect(false,e->ticket(tickets(e,false).convert(CloseRequest.newBuilder()
                    .setTicketId(arg(e,"ticketId")).setExpectedVersion(version(e)).build()))))
                .dataFetcher("changeTicketStatus", protect(false,e->ticket(tickets(e,false).changeStatus(TicketStatusRequest.newBuilder()
                    .setTicketId(arg(e,"ticketId")).setStatus(arg(e,"status")).setExpectedVersion(version(e)).build()))))
                .dataFetcher("acceptOffer", protect(false, e -> ticket(tickets(e, false).acceptOffer(
                    OfferRequest.newBuilder().setTicketId(arg(e, "ticketId")).setOfferId(arg(e, "offerId"))
                        .setExpectedVersion(version(e)).build()))))
                .dataFetcher("closeTicket", protect(false, e -> ticket(tickets(e, false).close(
                    CloseRequest.newBuilder().setTicketId(arg(e, "ticketId"))
                        .setExpectedVersion(version(e)).build())))))
            .build();
    }

    private Object customerTicket(DataFetchingEnvironment e) {
        String officeToken=token(e,false);
        if(officeToken==null)throw Status.UNAUTHENTICATED.asRuntimeException();
        var credentials=session(token(e,true));
        credentials.put(OFFICE_SESSION,officeToken);
        var response=TicketRpcGrpc.newBlockingStub(channel)
            .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(credentials))
            .withDeadlineAfter(4,TimeUnit.SECONDS)
            .getCustomerTicket(CustomerTicketRequest.newBuilder().setTicketId(arg(e,"ticketId")).build());
        return response.hasTicket()?ticket(response.getTicket()):null;
    }

    private OfficeRpcGrpc.OfficeRpcBlockingStub office(DataFetchingEnvironment e) {
        return OfficeRpcGrpc.newBlockingStub(channel)
            .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(session(token(e, false))))
            .withDeadlineAfter(4, TimeUnit.SECONDS);
    }

    private TicketRpcGrpc.TicketRpcBlockingStub tickets(DataFetchingEnvironment e, boolean customer) {
        return TicketRpcGrpc.newBlockingStub(channel)
            .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(session(token(e, customer))))
            .withDeadlineAfter(4, TimeUnit.SECONDS);
    }

    private static Metadata session(String token) {
        var metadata = new Metadata();
        metadata.put(SESSION, token);
        return metadata;
    }

    private static String token(DataFetchingEnvironment e, boolean customer) {
        var credentials = GatewayMain.credentials(e);
        return credentials == null ? null : (customer ? credentials.customer() : credentials.office());
    }

    private static DataFetcher<DataFetcherResult<Object>> protect(boolean customer, Function<DataFetchingEnvironment, Object> call) {
        return e -> {
            if (token(e, customer) == null) return failure(e, "Session expired. Refresh the office.");
            try {
                return DataFetcherResult.newResult().data(call.apply(e)).build();
            } catch (IllegalArgumentException invalid) {
                return failure(e, "Invalid request.");
            } catch (StatusRuntimeException unavailable) {
                return failure(e, publicError(unavailable.getStatus()));
            } catch (RuntimeException unexpected) {
                return failure(e, "The office is temporarily unavailable.");
            }
        };
    }

    private static String publicError(Status status) {
        String message=status.getDescription();
        // Only known settings validation text is surfaced; never forward arbitrary transport or database messages.
        if(message!=null && java.util.Set.of("Capacity cannot be below existing reservations",
                "Core states cannot be changed","Core states cannot be deleted","State name already exists",
                "Custom state limit reached","State colour must be #RRGGBB",
                "State name must be 1–40 letters, numbers or separated words",
                "Chat limit must be 0–20","Email limit must be 0–20","Idle timeout must be 0–86400",
                "Disconnect timeout must be 0–86400","Enable conversion before selecting Convert on end chat",
                "Chat-to-email conversion is disabled","Closed tickets cannot receive new messages",
                "Closed tickets cannot be converted","Only Chat tickets can convert to Email",
                "Only Chat tickets can end a chat","Only assigned tickets can change between Open and Pending").contains(message))return message;
        return publicMessage(status.getCode());
    }

    static String publicMessage(Status.Code code) {
        return switch (code) {
            case UNAUTHENTICATED -> "Session expired. Refresh the office.";
            case PERMISSION_DENIED -> "You cannot perform this action.";
            case INVALID_ARGUMENT -> "Invalid request.";
            case NOT_FOUND -> "Item not found.";
            case ALREADY_EXISTS, ABORTED, FAILED_PRECONDITION -> "The office changed. Refresh and try again.";
            case RESOURCE_EXHAUSTED -> "Office capacity reached. Try again later.";
            default -> "The office is temporarily unavailable.";
        };
    }

    private static DataFetcherResult<Object> failure(DataFetchingEnvironment e, String message) {
        return DataFetcherResult.newResult()
            .error(GraphqlErrorBuilder.newError(e).message(message).build())
            .build();
    }

    private static String arg(DataFetchingEnvironment e, String name) {
        return e.getArgument(name);
    }

    private static long version(DataFetchingEnvironment e) {
        return version(e,"version");
    }

    private static long version(DataFetchingEnvironment e,String argument) {
        long value = Long.parseLong(arg(e,argument));
        if (value < 1) throw new IllegalArgumentException("Invalid version.");
        return value;
    }

    private static Map<String, Object> snapshot(Snapshot snapshot) {
        return Map.of("birbs", snapshot.getBirbsList().stream().map(PlatformResolvers::birb).toList(),
                      "tickets", snapshot.getTicketsList().stream().map(PlatformResolvers::ticket).toList(),
                      "settings",settings(snapshot.getSettings()));
    }

    private static UpdatePoliciesRequest policyRequest(DataFetchingEnvironment e) {
        var b=UpdatePoliciesRequest.newBuilder().setChatLimit(e.getArgument("chatLimit")).setEmailLimit(e.getArgument("emailLimit"))
            .setIdleSeconds(e.getArgument("idleSeconds")).setDisconnectSeconds(e.getArgument("disconnectSeconds"))
            .setIdleStateId(arg(e,"idleStateId")).setDisconnectStateId(arg(e,"disconnectStateId")).setExpectedVersion(version(e));
        Boolean convert=e.getArgument("convertEnabled");
        String mode=e.getArgument("endChatMode");
        if(convert!=null)b.setConvertEnabled(convert);
        if(mode!=null)b.setEndChatMode(mode);
        return b.build();
    }

    private static Map<String,Object> removal(BirbRemoval r) {
        return Map.of("id",r.getId(),"version",Long.toString(r.getVersion()));
    }

    private static Map<String,Object> settings(OfficeSettings settings) {
        return Map.of("states",settings.getStatesList().stream().map(PlatformResolvers::state).toList(),
            "policies",policy(settings.getPolicies()),"appearance",appearance(settings.getAppearance()));
    }

    private static Map<String,Object> appearance(AppearanceSettings a) {
        return Map.of("theme",a.getTheme(),"accentColor",a.getAccentColor(),"version",Long.toString(a.getVersion()));
    }

    private static Map<String,Object> state(StateDefinition s) {
        return Map.of("id",s.getId(),"name",s.getName(),"colour",s.getColour(),"core",s.getCore(),
            "chatEligible",s.getChatEligible(),"emailEligible",s.getEmailEligible(),"destination",s.getDestination(),
            "version",Long.toString(s.getVersion()));
    }

    private static Map<String,Object> policy(PolicySettings p) {
        return Map.of("chatLimit",p.getChatLimit(),"emailLimit",p.getEmailLimit(),"idleSeconds",p.getIdleSeconds(),
            "disconnectSeconds",p.getDisconnectSeconds(),"idleStateId",p.getIdleStateId(),
            "disconnectStateId",p.getDisconnectStateId(),"version",Long.toString(p.getVersion()),
            "convertEnabled",p.getConvertEnabled(),"endChatMode",p.getEndChatMode());
    }

    private static Map<String, Object> birb(Birb b) {
        return Map.ofEntries(
            Map.entry("id", b.getId()), Map.entry("name", b.getName()), Map.entry("species", b.getSpecies()),
            Map.entry("colour", b.getColour()), Map.entry("state", b.getState()), Map.entry("connected", b.getConnected()),
            Map.entry("room", b.getRoom()), Map.entry("x", b.getX()), Map.entry("y", b.getY()),
            Map.entry("version", Long.toString(b.getVersion())), Map.entry("chatUsed", b.getChatUsed()),
            Map.entry("emailUsed", b.getEmailUsed()), Map.entry("chatMax", b.getChatMax()),
            Map.entry("emailMax", b.getEmailMax()), Map.entry("atDesk", b.getAtDesk()),
            Map.entry("idleDueAt", b.getIdleDueAt()), Map.entry("disconnectDueAt", b.getDisconnectDueAt()));
    }

    private static Map<String, Object> ticket(Ticket t) {
        return Map.ofEntries(
            Map.entry("id", t.getId()), Map.entry("channel", t.getChannel()), Map.entry("status", t.getStatus()),
            Map.entry("routingPhase", t.getRoutingPhase()), Map.entry("subject", t.getSubject()),
            Map.entry("birbId", t.getBirbId()), Map.entry("offerId", t.getOfferId()),
            Map.entry("offeredBirbId", t.getOfferedBirbId()), Map.entry("version", Long.toString(t.getVersion())),
            Map.entry("chatActive", t.getChatActive()), Map.entry("retryPaused", t.getRetryPaused()),
            Map.entry("assigneeName",t.getAssigneeName()),Map.entry("messages",
                t.getMessagesList().stream().map(m -> Map.of("id", m.getId(), "sender", m.getSender(), "body", m.getBody(), "senderName",m.getSenderName(), "createdAt",m.getCreatedAt())).toList()));
    }
}
