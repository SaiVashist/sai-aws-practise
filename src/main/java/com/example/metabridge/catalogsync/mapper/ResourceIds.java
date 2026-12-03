package com.example.metabridge.catalogsync.mapper;

import java.nio.charset.StandardCharsets;
import com.example.metabridge.catalogsync.support.SyncConfig;
import java.net.URLEncoder;
import java.security.MessageDigest;
import java.util.HexFormat;

/** Stable integration-owned IRIs; requires a Platform-approved namespace/prefix. */
public final class ResourceIds {
    private final String prefix;
    private final String namespace;
    public ResourceIds(SyncConfig config,String datasetIri,String namespace) {
        // Different Fabric datasets can legitimately refer to identically named dictionaries.
        this.prefix=config.resourcePrefix()+datasetKey(datasetIri)+"/";
        this.namespace=encode(namespace);
    }
    private static String datasetKey(String iri) {
        try {
            byte[] bytes=MessageDigest.getInstance("SHA-256")
                .digest(iri.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes).substring(0,24);
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    public String entity(String entity){return prefix+namespace+"/logical-data/"+encode(entity);}
    public String field(String entity,String field){return entity(entity)+"/logical-field/"+encode(field);}
    public boolean managed(String iri){return iri.startsWith(prefix+namespace+"/logical-data/");}
    public String entityKey(String iri){
        String start=prefix+namespace+"/logical-data/";
        if(!iri.startsWith(start)) throw new IllegalArgumentException("Unmanaged entity IRI");
        String after=iri.substring(start.length());
        if(after.contains("/"))throw new IllegalArgumentException("Not a Logical Data IRI");
        return decode(after);
    }
    public String fieldKey(String entity,String iri){
        String start=entity(entity)+"/logical-field/";
        if(!iri.startsWith(start)||iri.substring(start.length()).contains("/"))throw new IllegalArgumentException("Wrong field scope");
        return decode(iri.substring(start.length()));
    }
    private static String encode(String s){return URLEncoder.encode(s,StandardCharsets.UTF_8).replace("+","%20");}
    private static String decode(String s){return java.net.URLDecoder.decode(s,StandardCharsets.UTF_8);}
}
