package com.tinyceo.telemetry;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;

/** Fixed-cardinality, process-local metrics. No request strings or identifiers are accepted. */
public final class Metrics {
    public enum Counter {
        OFFICE_BOOTSTRAPS("office_bootstraps", "Successful office bootstrap requests, including reloads and resumes."),
        GUEST_ADMISSIONS("guest_admissions", "New synthetic guest accounts committed by this process."),
        TICKETS_CREATED("tickets_created", "New tickets committed by this process, excluding idempotent retries."),
        ROUTING_DRAINS_SUCCESS("routing_drains_success", "Successful worker routing calls."),
        ROUTING_DRAINS_FAILURE("routing_drains_failure", "Failed worker routing calls."),
        ROUTING_OFFERS("routing_offers", "Offers reported by successful routing calls, including reoffers."),
        GRAPHQL_RESULTS("graphql_results", "Completed GraphQL executions."),
        GRAPHQL_ERRORS("graphql_errors", "Completed GraphQL executions containing at least one error.");
        final String name, help;
        Counter(String name,String help){this.name="tinyceo_"+name+"_total";this.help=help;}
    }
    private static final String[] STATUS={"1xx","2xx","3xx","4xx","5xx","other"};
    private static final double[] BUCKETS={.01,.025,.05,.1,.25,.5,1,2.5,5,10};
    public static final Metrics INSTANCE = new Metrics();
    private final EnumMap<Counter,Long> counters=new EnumMap<>(Counter.class);
    private final long[] statuses=new long[STATUS.length], latency=new long[BUCKETS.length];
    private long requests, elapsedNanos;

    public Metrics(){for(var counter:Counter.values())counters.put(counter,0L);}
    public void increment(Counter counter){add(counter,1);}
    public synchronized void add(Counter counter,long amount){
        if(amount<0)throw new IllegalArgumentException("Counter increments must not be negative");
        counters.merge(counter,amount,Long::sum);
    }
    public synchronized void recordHttp(int status,long durationNanos){
        if(durationNanos<0)throw new IllegalArgumentException("Duration must not be negative");
        int index=status>=100&&status<600?status/100-1:5;
        statuses[index]++;requests++;elapsedNanos+=durationNanos;
        double seconds=durationNanos/1_000_000_000.0;
        for(int i=0;i<BUCKETS.length;i++)if(seconds<=BUCKETS[i])latency[i]++;
    }
    public synchronized void recordGraphql(boolean errors){
        increment(Counter.GRAPHQL_RESULTS);if(errors)increment(Counter.GRAPHQL_ERRORS);
    }
    public synchronized String render(){
        StringBuilder b=new StringBuilder();
        for(var counter:Counter.values()){
            family(b,counter.name,"counter",counter.help);
            sample(b,counter.name,counters.get(counter));
        }
        family(b,"tinyceo_http_requests_total","counter","Completed HTTP responses by bounded status class.");
        for(int i=0;i<STATUS.length;i++)sample(b,"tinyceo_http_requests_total{status_class=\""+STATUS[i]+"\"}",statuses[i]);
        family(b,"tinyceo_http_request_duration_seconds","histogram","Elapsed time of completed HTTP responses in seconds.");
        for(int i=0;i<BUCKETS.length;i++)sample(b,"tinyceo_http_request_duration_seconds_bucket{le=\""+BUCKETS[i]+"\"}",latency[i]);
        sample(b,"tinyceo_http_request_duration_seconds_bucket{le=\"+Inf\"}",requests);
        sample(b,"tinyceo_http_request_duration_seconds_count",requests);
        sample(b,"tinyceo_http_request_duration_seconds_sum",elapsedNanos/1_000_000_000.0);
        family(b,"tinyceo_process_uptime_seconds","gauge","Process runtime uptime, not a service availability guarantee.");
        sample(b,"tinyceo_process_uptime_seconds",ManagementFactory.getRuntimeMXBean().getUptime()/1000.0);
        return b.toString();
    }
    private static void family(StringBuilder b,String name,String type,String help){
        b.append("# HELP ").append(name).append(' ').append(help).append('\n');
        b.append("# TYPE ").append(name).append(' ').append(type).append('\n');
    }
    private static void sample(StringBuilder b,String name,Number value){b.append(name).append(' ').append(value).append('\n');}

    /** Optional private listener, never part of an app or public ingress router. */
    public static void startIfEnabled(){
        if(!Boolean.parseBoolean(System.getenv().getOrDefault("METRICS_ENABLED","false")))return;
        String bind=System.getenv().getOrDefault("METRICS_BIND","127.0.0.1");
        if(!bind.equals("127.0.0.1")&&!bind.equals("0.0.0.0"))throw new IllegalArgumentException("Invalid metrics bind address");
        try{
            var server=INSTANCE.server(bind,9464);
            Runtime.getRuntime().addShutdownHook(new Thread(()->server.stop(0)));
        }catch(IOException unavailable){System.err.println("Private metrics listener unavailable");}
    }
    HttpServer server(String bind,int port)throws IOException{
        var server=HttpServer.create(new InetSocketAddress(bind,port),8);
        server.createContext("/metrics",exchange->{
            try(exchange){
                if(!exchange.getRequestMethod().equals("GET")||!exchange.getRequestURI().getRawPath().equals("/metrics")){
                    exchange.sendResponseHeaders(404,-1);return;
                }
                byte[] body=render().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","text/plain; version=0.0.4; charset=utf-8");
                exchange.getResponseHeaders().set("Cache-Control","no-store");
                exchange.sendResponseHeaders(200,body.length);
                exchange.getResponseBody().write(body);
            }
        });
        // A single serial handler serves bounded, in-memory data; no worker pool or DB access.
        server.start();return server;
    }
}
