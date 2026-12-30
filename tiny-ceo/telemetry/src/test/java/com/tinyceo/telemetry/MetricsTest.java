package com.tinyceo.telemetry;

import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.Executors;
import static org.junit.jupiter.api.Assertions.*;

class MetricsTest {
    @Test void fixedCountersAndCumulativeHistogram() {
        Metrics m=new Metrics();
        m.increment(Metrics.Counter.GUEST_ADMISSIONS);
        m.add(Metrics.Counter.ROUTING_OFFERS,3);
        m.recordGraphql(true);m.recordGraphql(false);
        m.recordHttp(200,10_000_000);m.recordHttp(503,200_000_000);m.recordHttp(429,11_000_000_000L);
        String text=m.render();
        assertTrue(text.contains("tinyceo_guest_admissions_total 1\n"));
        assertTrue(text.contains("tinyceo_routing_offers_total 3\n"));
        assertTrue(text.contains("tinyceo_graphql_errors_total 1\n"));
        assertTrue(text.contains("tinyceo_graphql_results_total 2\n"));
        assertTrue(text.contains("tinyceo_http_requests_total{status_class=\"2xx\"} 1\n"));
        assertTrue(text.contains("tinyceo_http_requests_total{status_class=\"4xx\"} 1\n"));
        assertTrue(text.contains("tinyceo_http_requests_total{status_class=\"5xx\"} 1\n"));
        assertTrue(text.contains("tinyceo_http_request_duration_seconds_bucket{le=\"0.01\"} 1\n"));
        assertTrue(text.contains("tinyceo_http_request_duration_seconds_bucket{le=\"0.25\"} 2\n"));
        assertTrue(text.contains("tinyceo_http_request_duration_seconds_bucket{le=\"+Inf\"} 3\n"));
        assertTrue(text.contains("tinyceo_http_request_duration_seconds_count 3\n"));
        assertTrue(text.contains("tinyceo_http_request_duration_seconds_sum 11.21\n"));
        assertThrows(IllegalArgumentException.class,()->m.add(Metrics.Counter.GUEST_ADMISSIONS,-1));
    }
    @Test void concurrentUpdatesHaveNoLostCounts()throws Exception {
        Metrics m=new Metrics();
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()){
            for(int i=0;i<100;i++)pool.submit(()->{m.increment(Metrics.Counter.OFFICE_BOOTSTRAPS);m.recordHttp(200,1);});
        }
        assertTrue(m.render().contains("tinyceo_office_bootstraps_total 100\n"));
        assertTrue(m.render().contains("tinyceo_http_requests_total{status_class=\"2xx\"} 100\n"));
    }
    @Test void privateHttpExporterDoesNotExposeRequestData()throws IOException,InterruptedException {
        var server=new Metrics().server("127.0.0.1",0);
        try(var client=HttpClient.newHttpClient()){
            String base="http://127.0.0.1:"+server.getAddress().getPort();
            var response=client.send(HttpRequest.newBuilder(URI.create(base+"/metrics?name=PII_SENTINEL"))
                .header("Cookie","session=PII_SENTINEL").GET().build(),HttpResponse.BodyHandlers.ofString());
            assertEquals(200,response.statusCode());
            assertEquals("text/plain; version=0.0.4; charset=utf-8",response.headers().firstValue("Content-Type").orElseThrow());
            assertFalse(response.body().contains("PII_SENTINEL"));
            assertEquals(404,client.send(HttpRequest.newBuilder(URI.create(base+"/metrics/other")).GET().build(),HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(404,client.send(HttpRequest.newBuilder(URI.create(base+"/metrics")).POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.discarding()).statusCode());
        }finally{server.stop(0);}
    }
}
