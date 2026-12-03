package com.example.metabridge.catalogsync.catalog;

import com.fasterxml.jackson.databind.*;
import com.example.metabridge.catalogsync.support.SyncConfig;
import com.fasterxml.jackson.databind.node.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/** Catalog REST API adapter. Read operations strictly follow paginated `records`/`next`. */
public final class DataWorldClient {
    private final SyncConfig config;
    private final ObjectMapper json;
    private final HttpClient http;
    private final String token;
    private final String resources;
    private final String relationships;

    public DataWorldClient(SyncConfig config,ObjectMapper json,String token) {
        this.config=config;this.json=json;this.token=Objects.requireNonNull(token);
        this.http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
        String owner=enc(config.owner());
        this.resources=config.apiBase()+"/v0/metadata/resources/"+owner;
        this.relationships=config.apiBase()+"/v0/metadata/relationships/"+owner+"/iri";
    }
    public Optional<JsonNode> resource(String iri) throws Exception {
        HttpResponse<String> response=request("GET",resources+"?iri="+enc(iri),null,true);
        if(response.statusCode()==404) return Optional.empty();
        JsonNode r=parse(response.body());
        if(!r.isObject()||!iri.equals(string(r,"iri"))) throw new IllegalStateException("Unexpected resource response/IRI mismatch");
        return Optional.of(r);
    }
    /** Fetches all pages; never treats failed, malformed or inconsistent reads as an empty catalog. */
    public List<JsonNode> related(String parent,String relationIri) throws Exception {
        ArrayNode filters=json.createArrayNode();filters.add(relationIri);
        ObjectNode body=json.createObjectNode();body.set("byRelationTypes",filters);
        List<JsonNode> records=new ArrayList<>();
        String cursor=null;Set<String> seenCursors=new HashSet<>();
        for(int page=0;page<1000;page++) {
            String url=relationships+"?iri="+enc(parent)+"&limit=100"+(cursor==null?"":"&next="+enc(cursor));
            JsonNode payload=parse(request("POST",url,body,true).body());
            if(!payload.isObject()||!payload.has("records")||!payload.get("records").isArray())
                throw new IllegalStateException("Unrecognized related-resources response; expected records[]");
            if(payload.has("consistent")&&payload.path("consistent").isBoolean()&&!payload.path("consistent").booleanValue())
                throw new IllegalStateException("Catalog relationships reported inconsistent response");
            for(JsonNode record:payload.get("records")) {
                if(!record.isObject()||string(record,"iri")==null)throw new IllegalStateException("Related record lacks IRI");
                records.add(record);
            }
            JsonNode next=payload.path("next");
            if(next.isMissingNode()||next.isNull()||next.asText().isBlank()) return records;
            cursor=next.asText();
            if(!seenCursors.add(cursor)) throw new IllegalStateException("Repeated pagination cursor");
        }
        throw new IllegalStateException("Excessive catalog pagination");
    }
    public String createResource(String iri,String title,String type,String collection,Map<String,Object> properties) throws Exception {
        ObjectNode body=json.createObjectNode();
        body.put("iri",iri);body.put("title",title);body.put("type",type);
        body.putArray("collections").add(collection);
        body.set("properties",json.valueToTree(properties));
        // Do not blindly retry a potentially successful POST. Orchestrator can re-read on retry.
        // The resource POST may return an empty or differently shaped success body.
        // Rely on the subsequent GET-by-requested-IRI in CreateExecutor to verify creation.
        request("POST",resources,body,false);
        return iri;
    }
    public void updateResource(String iri,Map<String,Object> props) throws Exception {
        if(props.isEmpty())return;
        ObjectNode body=json.createObjectNode();body.set("properties",json.valueToTree(props));
        request("PATCH",resources+"?iri="+enc(iri)+"&updateListBy=REPLACE",body,true);
    }
    public void relationship(String rel,String sourceIri,String sourceType,String targetIri,boolean create) throws Exception {
        ObjectNode body=json.createObjectNode();body.put("iri",rel);
        body.put("sourceIri",sourceIri);body.put("sourceType",sourceType);body.put("targetIri",targetIri);
        // The endpoint uses configured graph direction, not UI presentation labels.
        request("POST",relationships+(create?"/create":"/delete"),body,false);
    }
    private HttpResponse<String> request(String method,String url,JsonNode body,boolean retry) throws Exception {
        String text=body==null?null:json.writeValueAsString(body);
        int attempts=retry?4:1;
        for(int i=0;i<attempts;i++) {
            HttpRequest.Builder b=HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(25))
                .header("Authorization","Bearer "+token)
                .header("Accept","application/json");
            if(text!=null)b.header("Content-Type","application/json");
            b.method(method,text==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(text,StandardCharsets.UTF_8));
            HttpResponse<String> r;
            try {r=http.send(b.build(),HttpResponse.BodyHandlers.ofString());}
            catch(java.io.IOException ex) {if(i==attempts-1)throw ex;pause(i);continue;}
            int status=r.statusCode();
            if(status>=200&&status<300)return r;
            if(status==404&&method.equals("GET"))return r;
            if(retry&&(status==429||status==500||status==502||status==503||status==504)&&i<attempts-1){pause(i);continue;}
            // Avoid returning sensitive server messages or secrets in Lambda logs.
            throw new ApiException(method,status,"data.world API "+method+" failed (HTTP "+status+")");
        }
        throw new IllegalStateException("HTTP request exhausted retries");
    }
    private static void pause(int attempt) throws InterruptedException {Thread.sleep(250L*(1L<<attempt));}
    private JsonNode parse(String text) throws Exception {return json.readTree(text==null||text.isBlank()?"{}":text);}
    private static String string(JsonNode n,String k){JsonNode v=n.path(k);return v.isMissingNode()||v.isNull()?null:v.asText();}
    static String enc(String s){return java.net.URLEncoder.encode(s,StandardCharsets.UTF_8);}
    public static final class ApiException extends RuntimeException {
        public final int status;
        ApiException(String method,int status,String message){super(message);this.status=status;}
    }
}
