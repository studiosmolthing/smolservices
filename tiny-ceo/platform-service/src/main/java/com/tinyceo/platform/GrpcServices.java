package com.tinyceo.platform;

import com.tinyceo.contracts.*;
import io.grpc.*;
import io.grpc.stub.StreamObserver;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.function.Supplier;

/** gRPC exposes business operations only to the internal gateway and worker. */
final class GrpcServices implements ServerInterceptor {
    private static final Metadata.Key<String> SESSION_HEADER = Metadata.Key.of("x-tiny-session",Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> OFFICE_SESSION_HEADER = Metadata.Key.of("x-tiny-office-session",Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> WORKER_HEADER = Metadata.Key.of("x-tiny-worker",Metadata.ASCII_STRING_MARSHALLER);
    private static final Context.Key<String> SESSION = Context.key("session");
    private static final Context.Key<String> OFFICE_SESSION = Context.key("office-session");
    private static final Context.Key<String> WORKER = Context.key("worker");
    private final Database db;
    private final OfficeStore office;
    private final TicketStore tickets;
    private final RoutingStore routing;
    private final PresenceStore presence;
    private final SettingsStore settings;
    private final String workerToken;

    GrpcServices(Database db, String workerToken) {
        this.db=db;
        tickets=new TicketStore(db);
        office=new OfficeStore(db,tickets);
        routing=new RoutingStore(db,tickets);
        presence=new PresenceStore(db,tickets);
        settings=new SettingsStore(db,tickets);
        this.workerToken=workerToken;
    }

    @Override public <ReqT,RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT,RespT> call,
            Metadata headers, ServerCallHandler<ReqT,RespT> next) {
        Context context=Context.current().withValue(SESSION,java.util.Objects.toString(headers.get(SESSION_HEADER),""))
            .withValue(OFFICE_SESSION,java.util.Objects.toString(headers.get(OFFICE_SESSION_HEADER),""))
            .withValue(WORKER,java.util.Objects.toString(headers.get(WORKER_HEADER),""));
        return Contexts.interceptCall(context,call,headers,next);
    }

    BindableService office() {
        return new OfficeRpcGrpc.OfficeRpcImplBase() {
            @Override public void resolveOfficeSession(Empty r, StreamObserver<OfficeSession> response) {
                respond(response, () -> db.tx(c -> OfficeSession.newBuilder()
                    .setWorkspaceId(Access.require(c, SESSION.get(), Access.OFFICE).workspace().toString()).build()));
            }
            @Override public void getOffice(Empty r, StreamObserver<Snapshot> response) {
                respond(response,()->office.snapshot(SESSION.get()));
            }
            @Override public void recruitBirb(RecruitRequest r,StreamObserver<Birb> response) {
                respond(response,()->office.recruit(SESSION.get(),r));
            }
            @Override public void editBirb(EditBirbRequest r,StreamObserver<Birb> response) {
                respond(response,()->office.edit(SESSION.get(),r));
            }
            @Override public void removeBirb(RemoveBirbRequest r,StreamObserver<BirbRemoval> response) {
                respond(response,()->office.remove(SESSION.get(),r));
            }
            @Override public void changeState(StateRequest r,StreamObserver<Birb> response) {
                respond(response,()->office.changeState(SESSION.get(),r));
            }
            @Override public void setLaptopConnection(LaptopConnectionRequest r,StreamObserver<Birb> response) {
                respond(response,()->presence.setLaptop(SESSION.get(),r));
            }
            @Override public void setAtDesk(DeskPresenceRequest r,StreamObserver<Birb> response) {
                respond(response,()->presence.setAtDesk(SESSION.get(),r));
            }
            @Override public void createState(CreateStateRequest r,StreamObserver<StateDefinition> response) {
                respond(response,()->settings.create(SESSION.get(),r));
            }
            @Override public void updateState(UpdateStateRequest r,StreamObserver<StateDefinition> response) {
                respond(response,()->settings.update(SESSION.get(),r));
            }
            @Override public void deleteState(DeleteStateRequest r,StreamObserver<OfficeSettings> response) {
                respond(response,()->settings.delete(SESSION.get(),r));
            }
            @Override public void updateAppearance(UpdateAppearanceRequest r,StreamObserver<AppearanceSettings> response) {
                respond(response,()->settings.updateAppearance(SESSION.get(),r));
            }
            @Override public void updatePolicies(UpdatePoliciesRequest r,StreamObserver<PolicySettings> response) {
                respond(response,()->settings.updatePolicies(SESSION.get(),r));
            }
        };
    }

    BindableService tickets() {
        return new TicketRpcGrpc.TicketRpcImplBase() {
            @Override public void createTicket(TicketRequest r,StreamObserver<Ticket> response) {
                respond(response,()->tickets.create(SESSION.get(),r));
            }
            @Override public void acceptOffer(OfferRequest r,StreamObserver<Ticket> response) {
                respond(response,()->tickets.accept(SESSION.get(),r));
            }
            @Override public void reply(ReplyRequest r,StreamObserver<Ticket> response) {
                respond(response,()->tickets.reply(SESSION.get(),r));
            }
            @Override public void close(CloseRequest r,StreamObserver<Ticket> response) {
                respond(response,()->tickets.close(SESSION.get(),r));
            }
            @Override public void getCustomerTicket(CustomerTicketRequest r,StreamObserver<CustomerTicketResult> response) {
                respond(response,()->tickets.getCustomerTicket(SESSION.get(),OFFICE_SESSION.get(),r));
            }
            @Override public void customerReply(CustomerReplyRequest r,StreamObserver<Ticket> response) {
                respond(response,()->tickets.customerReply(SESSION.get(),r));
            }
            @Override public void endChat(EndChatRequest r,StreamObserver<Ticket> response) {
                respond(response,()->tickets.endChat(SESSION.get(),r));
            }
            @Override public void convert(CloseRequest r,StreamObserver<Ticket> response) {
                respond(response,()->tickets.convert(SESSION.get(),r));
            }
            @Override public void changeStatus(TicketStatusRequest r,StreamObserver<Ticket> response) {
                respond(response,()->tickets.changeStatus(SESSION.get(),r));
            }
        };
    }

    BindableService routing() {
        return new RoutingRpcGrpc.RoutingRpcImplBase() {
            @Override public void drainPending(Empty r,StreamObserver<RouteResult> response) {
                respond(response,()->{
                    requireWorker();
                    return RouteResult.newBuilder().setRouted(routing.drain()).build();
                });
            }
            @Override public void acknowledgeOutbox(AcknowledgeOutboxRequest r,StreamObserver<Empty> response) {
                respond(response,()->{
                    requireWorker();
                    OutboxRetention.acknowledge(db,r.getEventsList());
                    return Empty.getDefaultInstance();
                });
            }
        };
    }

    private void requireWorker() {
        String actual=WORKER.get();
        if (actual==null || !MessageDigest.isEqual(workerToken.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8)))
            throw Status.PERMISSION_DENIED.withDescription("Worker credential required").asRuntimeException();
    }

    private static <T> void respond(StreamObserver<T> response,Supplier<T> operation) {
        try {
            T result=operation.get();
            response.onNext(result);
            response.onCompleted();
        } catch (StatusRuntimeException e) {
            response.onError(e);
        } catch (RuntimeException e) {
            System.err.println("RPC operation failed: "+e.getClass().getSimpleName());
            response.onError(Status.INTERNAL.withDescription("Operation failed").asRuntimeException());
        }
    }
}
