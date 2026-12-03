package com.example.metabridge.catalogsync.support;

import java.net.URI;
import java.util.*;

/** Strong validation of every write-sensitive configuration value. */
public record SyncConfig(
    String owner, String apiBase, String secretArn, String stateTable,
    String resourcePrefix, String logicalDataType, String logicalFieldType,
    String logicalDataElementType, String fabricDatasetType,
    String logicalDataCollection, String logicalFieldCollection,
    String datasetToDataRelation, String fieldToDataRelation,
    Map<String,String> propertyIris, boolean dryRun, boolean allowUnlink,
    boolean fullSnapshot, boolean strictProperties, boolean updateDataset,
    String versionSource, String fmUrlPointer, Set<String> allowedBuckets) {

    public static SyncConfig fromEnv() { return from(System.getenv()); }

    public static SyncConfig from(Map<String,String> e) {
        Map<String,String> props = new LinkedHashMap<>();
        property(e,props,"description","DW_PROPERTY_DESCRIPTION_IRI","http://purl.org/dc/terms/description");
        property(e,props,"dataType","DW_PROPERTY_DATA_TYPE_IRI","");
        property(e,props,"mandatory","DW_PROPERTY_MANDATORY_IRI","");
        property(e,props,"maxLength","DW_PROPERTY_MAX_LENGTH_IRI","");
        property(e,props,"abbreviatedName","DW_PROPERTY_ABBREVIATED_NAME_IRI","");
        property(e,props,"latestVersion","DW_PROPERTY_LATEST_VERSION_IRI","");
        property(e,props,"fmUrl","DW_PROPERTY_FM_URL_IRI","");
        String prefix = req(e,"DW_MANAGED_RESOURCE_IRI_PREFIX");
        validIri(prefix);
        if (!prefix.endsWith("/")) throw new IllegalArgumentException("Managed resource IRI prefix must end with /");
        String base = e.getOrDefault("DW_API_BASE", "https://api.data.world").replaceAll("/+$", "");
        if (!URI.create(base).getScheme().equals("https")) throw new IllegalArgumentException("data.world API must use HTTPS");
        String versionSource = e.getOrDefault("VERSION_SOURCE", "NONE");
        if (!List.of("NONE","DICTIONARY_VERSION","DICTIONARY_REVISION").contains(versionSource))
            throw new IllegalArgumentException("Unsupported VERSION_SOURCE");
        if (req(e,"DW_DATASET_TO_LOGICAL_DATA_REL_IRI").equals(req(e,"DW_FIELD_TO_LOGICAL_DATA_REL_IRI")))
            throw new IllegalArgumentException("Dataset and field relationships must have distinct IRIs");
        String rawBuckets=e.getOrDefault("ALLOWED_S3_BUCKETS","");
        if (rawBuckets.isBlank()) throw new IllegalArgumentException("ALLOWED_S3_BUCKETS must be explicitly set");
        Set<String> buckets=new HashSet<>();
        for(String b:rawBuckets.split(",")) buckets.add(b.trim());
        return new SyncConfig(req(e,"DW_OWNER"),base,req(e,"DW_TOKEN_SECRET_ARN"),req(e,"SYNC_STATE_TABLE"),
            prefix,iri(e,"DW_LOGICAL_DATA_TYPE_IRI"),iri(e,"DW_LOGICAL_FIELD_TYPE_IRI"),
            iri(e,"DW_LOGICAL_DATA_ELEMENT_TYPE_IRI"),iri(e,"DW_FABRIC_DATASET_TYPE_IRI"),
            iri(e,"DW_LOGICAL_DATA_COLLECTION_IRI"),iri(e,"DW_LOGICAL_FIELD_COLLECTION_IRI"),
            iri(e,"DW_DATASET_TO_LOGICAL_DATA_REL_IRI"),iri(e,"DW_FIELD_TO_LOGICAL_DATA_REL_IRI"),
            Map.copyOf(props),bool(e,"DRY_RUN",true),bool(e,"ALLOW_UNLINK",false),
            bool(e,"FULL_SNAPSHOT",false),bool(e,"STRICT_PROPERTY_MAPPING",true),
            bool(e,"UPDATE_DATASET_PROPERTIES",false), versionSource,
            e.getOrDefault("FM_URL_JSON_POINTER", ""),Set.copyOf(buckets));
    }
    private static void property(Map<String,String> env,Map<String,String> out,String key,String variable,String fallback) {
        String iri=env.getOrDefault(variable,fallback);
        if (!iri.isBlank()) { validIri(iri);out.put(key,iri); }
    }
    private static String iri(Map<String,String> e,String name) {String v=req(e,name);validIri(v);return v;}
    private static String req(Map<String,String> e,String key) {
        String v=e.get(key);if(v==null||v.isBlank()||v.contains("<")) throw new IllegalArgumentException("Missing or placeholder config: "+key);return v.trim();
    }
    private static void validIri(String iri) {
        URI u=URI.create(iri);
        if (!("https".equals(u.getScheme())||"http".equals(u.getScheme())||"urn".equals(u.getScheme())))
            throw new IllegalArgumentException("Invalid IRI scheme: "+iri);
    }
    private static boolean bool(Map<String,String> e,String key,boolean d) {
        String s=e.get(key);if(s==null) return d;
        if (!s.equalsIgnoreCase("true")&&!s.equalsIgnoreCase("false")) throw new IllegalArgumentException("Invalid boolean for "+key);
        return Boolean.parseBoolean(s);
    }
}
