package com.tinyceo.platform;

import com.tinyceo.contracts.RecruitRequest;
import com.tinyceo.contracts.StateRequest;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.vertx.core.Vertx;
import io.vertx.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class MySqlGuestResetTest {
    private static final String PATH="/api/v1/guest-sessions/reset";

    @Test
    @EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
    void resetRetiresOnlyCurrentGuestWorkspaceAndRotatesBothRoles() throws Exception {
        Database db=new Database(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USER"),System.getenv("DB_TEST_PASSWORD"));
        db.migrate();
        Access access=new Access(db);
        Access.Session old=access.guest(null), other=access.guest(null);
        Access.Session customer=access.customer(old.token(),null);
        String subject="reset-test-"+UUID.randomUUID();
        Access.Session ceo=new CeoStore(db,subject).login(subject);
        OfficeStore office=new OfficeStore(db,new TicketStore(db));
        var bird=office.recruit(old.token(),newBird());
        var untouched=office.recruit(other.token(),newBird());
        var ceoBird=office.recruit(ceo.token(),newBird());
        var expiry=db.tx(c->Database.one(c,"SELECT expires_at FROM accounts WHERE account_id=?",r->r.getTimestamp(1),old.actor().account()));
        assertEquals(Status.Code.PERMISSION_DENIED,assertThrows(StatusRuntimeException.class,()->access.resetGuest(ceo.token())).getStatus().getCode());
        assertEquals(Status.Code.UNAUTHENTICATED,assertThrows(StatusRuntimeException.class,()->access.resetGuest(customer.token())).getStatus().getCode());

        // Exercise actual HTTP route and cookie rotation, not only the store.
        Vertx vertx=Vertx.vertx();
        try(var executor=Executors.newVirtualThreadPerTaskExecutor(); var client=HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            var server=vertx.createHttpServer().requestHandler(new PlatformMain(vertx,db,false,null,executor).router())
                .listen(0,"127.0.0.1").toCompletionStage().toCompletableFuture().join();
            String origin="http://127.0.0.1:"+server.actualPort();
            String cookies="tiny_office="+old.token()+"; tiny_customer="+customer.token();
            assertEquals(403,send(client,origin,"POST",cookies,"{\"confirm\":true}",false).statusCode());
            assertEquals(400,send(client,origin,"POST",cookies,"{\"confirm\":false}",true).statusCode());
            assertEquals(400,send(client,origin,"POST",cookies,"{\"confirm\":true,\"workspaceId\":\""+other.actor().workspace()+"\"}",true).statusCode());
            assertEquals(404,send(client,origin,"GET",cookies,null,true).statusCode());
            var response=send(client,origin,"POST",cookies,"{\"confirm\":true}",true);
            assertEquals(200,response.statusCode(),response.body());
            var setCookies=response.headers().allValues("Set-Cookie");
            assertEquals(2,setCookies.size());
            String newToken=setCookies.stream().filter(x->x.startsWith("tiny_office=")).findFirst().orElseThrow().split(";")[0].substring("tiny_office=".length());
            assertTrue(setCookies.stream().anyMatch(x->x.startsWith("tiny_customer=;")&&x.contains("Max-Age=0")));
            assertTrue(setCookies.stream().allMatch(x->x.contains("HttpOnly")&&x.contains("SameSite=Strict")));
            var fresh=access.guest(newToken);
            assertEquals(old.actor().account(),fresh.actor().account());
            assertNotEquals(old.actor().workspace(),fresh.actor().workspace());
            assertEquals(fresh.actor().workspace().toString(),new JsonObject(response.body()).getString("workspaceId"));
            assertEquals(0,office.snapshot(newToken).getBirbsCount());
            assertEquals(0,office.snapshot(newToken).getTicketsCount());
            assertEquals("LIGHT",office.snapshot(newToken).getSettings().getAppearance().getTheme());
            assertEquals(Status.Code.UNAUTHENTICATED,assertThrows(StatusRuntimeException.class,()->office.snapshot(old.token())).getStatus().getCode());
            assertEquals(Status.Code.UNAUTHENTICATED,assertThrows(StatusRuntimeException.class,()->access.customer(old.token(),customer.token())).getStatus().getCode());
            assertNull(db.tx(c->Access.lookup(c,customer.token(),Access.CUSTOMER)));
            assertEquals(Status.Code.NOT_FOUND,assertThrows(StatusRuntimeException.class,()->office.changeState(newToken,
                StateRequest.newBuilder().setBirbId(bird.getId()).setState("ONLINE").setExpectedVersion(bird.getVersion()).build())).getStatus().getCode());
            assertEquals(untouched,office.snapshot(other.token()).getBirbs(0));
            assertEquals(ceoBird,office.snapshot(ceo.token()).getBirbs(0));
            assertEquals(expiry,db.tx(c->Database.one(c,"SELECT expires_at FROM accounts WHERE account_id=?",r->r.getTimestamp(1),old.actor().account())));
            assertTrue(db.<Boolean>tx(c->Database.one(c,"SELECT retired_at IS NOT NULL FROM workspaces WHERE workspace_id=?",r->r.getBoolean(1),old.actor().workspace())));
            int retained=db.tx(c->Database.one(c,"SELECT COUNT(*) FROM birbs WHERE workspace_id=?",r->r.getInt(1),old.actor().workspace()));
            assertEquals(1,retained);
            long generation=db.tx(c->Database.one(c,"SELECT generation FROM workspaces WHERE workspace_id=?",r->r.getLong(1),fresh.actor().workspace()));
            assertEquals(2,generation);
            assertNotEquals(customer.token(),access.customer(newToken,customer.token()).token());
            assertEquals(Status.Code.RESOURCE_EXHAUSTED,assertThrows(StatusRuntimeException.class,()->access.resetGuest(newToken)).getStatus().getCode());
        } finally {vertx.close().toCompletionStage().toCompletableFuture().join();}
    }

    private static RecruitRequest newBird(){
        return RecruitRequest.newBuilder().setBirbId(UUID.randomUUID().toString()).setName("Lulu")
            .setSpecies("cockatiel").setColour("lutino").build();
    }

    private static HttpResponse<String> send(HttpClient client,String origin,String method,String cookies,String body,boolean guarded) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create(origin+PATH)).header("Cookie",cookies).header("Origin",origin);
        if(guarded)builder.header("X-Tiny-Request","1");
        if(body!=null)builder.header("Content-Type","application/json");
        return client.send(builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString());
    }
}
