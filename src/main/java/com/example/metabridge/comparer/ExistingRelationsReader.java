package someother.other.atlas.getExistingAndCompare;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import someother.other.atlas.model.CatalogSnapshot;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;

/**
 * Direct HTTPS requests using the existing bearer token.
 * Reads ALL Logical Data directly linked to dataset, then fields linked to each.
 * No data.world SDK, DynamoDB, writes, or resource creation.
 *
 * The original nested hierarchy is preserved in qualified NAMES, not LD->LD links.
 * The relationship response is an adjacency listing; direction must be verified
 * from the approved catalog relationship definitions before mutations.
 */
public final class ExistingRelationsReader {

    private static final String BASE = "https://api.data.world/v0/metadata/relationships/";
    private static final int PAGE_SIZE = 100;
    private static final int MAX_NODES = 10_000;
    private static final int MAX_PAGES_PER_RESOURCE = 10_000;

    private final HttpClient http;
    private final ObjectMapper json;
    private final RelationConfig config;

    public ExistingRelationsReader(RelationConfig config) {
        this(config, HttpClient.newHttpClient(), new ObjectMapper());
    }

    // Package-private for controlled tests.
    ExistingRelationsReader(RelationConfig config, HttpClient http, ObjectMapper json) {
        this.config = config;
        this.http = http;
        this.json = json;
    }

    public CatalogSnapshot readExisting(String datasetIri, String bearerToken) throws Exception {
        if (datasetIri == null || datasetIri.isBlank()
                || bearerToken == null || bearerToken.isBlank()) {
            throw new IllegalArgumentException("datasetIri and bearerToken are required");
        }

        CatalogSnapshot result = new CatalogSnapshot(datasetIri);
        Map<String, Map<String,Object>> propertiesCache = new HashMap<>();
        Map<String, String> dataIrisByName = new LinkedHashMap<>();

        // One hop only: dataset directly links every Logical Data, including
        // Struct-derived qualified names, e.g. policy.insurance.address.
        for (JsonNode record : fetchAll(datasetIri, bearerToken,
                List.of(config.datasetToDataRelIri()),
                List.of(config.logicalDataTypeIri()))) {

            if (!hasRelation(record, config.datasetToDataRelIri())) continue;
            if (!config.logicalDataTypeIri().equals(typeIri(record))) continue;

            String name = requiredText(record, "title");
            String iri = requiredText(record, "iri");
            result.addLogicalData(name, iri,
                    getResourceProperties(iri, bearerToken, propertiesCache));
            result.addLink(new CatalogSnapshot.Link(
                    CatalogSnapshot.Kind.DATASET_TO_DATA,
                    null, datasetIri, name, iri, config.datasetToDataRelIri()));
            dataIrisByName.put(name, iri);
            if (dataIrisByName.size() > MAX_NODES) {
                throw new IllegalStateException("Exceeded maximum dataset Logical Data count");
            }
        }

        // One additional hop per discovered Logical Data: retrieve its fields.
        // DO NOT look for nested Logical Data links: those do not exist here.
        for (Map.Entry<String, String> entry : dataIrisByName.entrySet()) {
            String dataName = entry.getKey();
            String dataIri = entry.getValue();
            for (JsonNode record : fetchAll(dataIri, bearerToken,
                    List.of(config.fieldToDataRelIri()),
                    List.of(config.logicalFieldTypeIri()))) {

                if (!config.logicalFieldTypeIri().equals(typeIri(record))) continue;
                if (!hasRelation(record, config.fieldToDataRelIri())) continue;

                String fieldName = requiredText(record, "title");
                String fieldIri = requiredText(record, "iri");
                result.addField(dataIri, fieldName, fieldIri,
                        getResourceProperties(fieldIri, bearerToken, propertiesCache));
                result.addLink(new CatalogSnapshot.Link(
                        CatalogSnapshot.Kind.FIELD_TO_DATA,
                        dataName, dataIri, fieldName, fieldIri,
                        config.fieldToDataRelIri()));
            }
        }
        return result;
    }

    /**
     * Get the canonical resource property map, rather than assuming that an
     * adjacency-list record contains all updatable metadata properties.
     * Any failed/invalid GET aborts comparison. No silent empty fallback.
     */
    private Map<String, Object> getResourceProperties(
            String iri, String token,
            Map<String, Map<String, Object>> cache) throws Exception {
        Map<String, Object> cached = cache.get(iri);
        if (cached != null) return cached;

        String url = "https://api.data.world/v0/metadata/resources/"
                + URLEncoder.encode(config.owner(), StandardCharsets.UTF_8)
                + "?iri=" + URLEncoder.encode(iri, StandardCharsets.UTF_8);
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "application/json")
                .GET().build();
        HttpResponse<String> response = http.send(request,
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException("Get Resource failed with HTTP " + response.statusCode());
        }
        JsonNode body = json.readTree(response.body());
        if (body == null || !body.isObject()
                || !body.path("iri").isTextual()
                || !iri.equals(body.path("iri").asText())
                || !body.path("properties").isObject()) {
            throw new IllegalStateException("Invalid or mismatched Get Resource response for " + iri);
        }
        // Convert JSON scalar/array values into ordinary immutable-compatible
        // Java values used by the pure decision engine. Null properties count
        // as absent, NOT as a request to delete a property.
        Map<String, Object> properties = new LinkedHashMap<>();
        body.path("properties").fields().forEachRemaining(entry -> {
            if (!entry.getValue().isNull()) {
                properties.put(entry.getKey(), json.convertValue(entry.getValue(), Object.class));
            }
        });
        Map<String, Object> result = Map.copyOf(properties);
        cache.put(iri, result);
        return result;
    }

    private ArrayNode fetchAll(String iri, String token,
                               List<String> relationTypes,
                               List<String> resourceTypes) throws Exception {
        ArrayNode collected = json.createArrayNode();
        Set<String> seenCursors = new HashSet<>();
        String cursor = null;
        int pages = 0;

        do {
            if (++pages > MAX_PAGES_PER_RESOURCE) {
                throw new IllegalStateException("Exceeded relationship pagination limit");
            }
            String url = BASE + URLEncoder.encode(config.owner(), StandardCharsets.UTF_8)
                    + "/iri?iri=" + URLEncoder.encode(iri, StandardCharsets.UTF_8)
                    + "&limit=" + PAGE_SIZE;
            if (cursor != null) {
                url += "&next=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8);
            }

            ObjectNode filters = json.createObjectNode();
            ArrayNode relationFilter = filters.putArray("byRelationTypes");
            relationTypes.forEach(relationFilter::add);
            ArrayNode resourceFilter = filters.putArray("byResourceTypes");
            resourceTypes.forEach(resourceFilter::add);

            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(30))
                    .header("Authorization", "Bearer " + token)
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(filters)))
                    .build();

            HttpResponse<String> response = http.send(request,
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                // Never interpret a failed GET as an empty catalog.
                throw new IllegalStateException(
                        "Get Related Resources failed with HTTP " + response.statusCode());
            }
            JsonNode body = json.readTree(response.body());
            if (body == null || !body.isObject() || !body.path("records").isArray()) {
                throw new IllegalStateException("Invalid related-resources response: records[] missing");
            }
            collected.addAll((ArrayNode) body.path("records"));

            JsonNode nextNode = body.get("next");
            if (nextNode != null && !nextNode.isNull() && !nextNode.isTextual()) {
                throw new IllegalStateException("Invalid pagination cursor type");
            }
            cursor = nextNode == null || nextNode.isNull() || nextNode.asText().isBlank()
                    ? null : nextNode.asText();
            if (cursor != null && !seenCursors.add(cursor)) {
                throw new IllegalStateException("Repeated pagination cursor");
            }
        } while (cursor != null);
        return collected;
    }

    private static boolean hasRelation(JsonNode record, String relationIri) {
        JsonNode relations = record.path("relationshipTypes");
        if (!relations.isArray()) {
            throw new IllegalStateException("Missing relationshipTypes[] for related resource");
        }
        for (JsonNode entry : relations) {
            if (relationIri.equals(entry.asText())) return true;
        }
        return false;
    }

    private static String typeIri(JsonNode record) {
        JsonNode type = record.path("resourceDetails").path("typeDetails").path("id");
        if (!type.isTextual() || type.asText().isBlank()) {
            throw new IllegalStateException("Related resource missing resourceDetails.typeDetails.id");
        }
        return type.asText();
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isTextual() || value.asText().isBlank()) {
            throw new IllegalStateException("Related resource missing " + field);
        }
        return value.asText();
    }

}
