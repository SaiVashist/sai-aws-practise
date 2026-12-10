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
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.Set;

/**
 * Direct HTTPS requests using the existing bearer token.
 * Traverses dataset -> root Logical Data -> nested Logical Data and Logical Fields.
 * No data.world SDK, DynamoDB, writes, or resource creation.
 *
 * DIRECTION CAVEAT: related-resources records don't establish which end is source.
 * Nested Logical Data children are recognized by the agreed parent-first name
 * (e.g., Policy -> policy.insurance), in addition to type and relation IRI.
 */
public final class ExistingRelationsReader {

    private static final String BASE = "https://api.data.world/v0/metadata/relationships/";
    private static final int PAGE_SIZE = 100;
    private static final int MAX_NODES = 10_000;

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
        Queue<CatalogSnapshot.LogicalDataNode> pending = new ArrayDeque<>();
        Set<String> visited = new HashSet<>();

        // First hop: dataset -> Logical Data, only approved relationship IRI.
        for (JsonNode record : fetchAll(datasetIri, bearerToken,
                List.of(config.datasetToDataRelIri()),
                List.of(config.logicalDataTypeIri()))) {

            if (!hasRelation(record, config.datasetToDataRelIri())) continue;
            if (!config.logicalDataTypeIri().equals(typeIri(record))) continue;

            String name = requiredText(record, "title");
            String iri = requiredText(record, "iri");
            result.addLogicalData(name, iri);
            result.addLink(new CatalogSnapshot.Link(
                    CatalogSnapshot.Kind.DATASET_TO_DATA,
                    null, datasetIri, name, iri, config.datasetToDataRelIri()));
            pending.add(new CatalogSnapshot.LogicalDataNode(name, iri));
        }

        // Follow direct children, not every backward/sideways link.
        while (!pending.isEmpty()) {
            if (visited.size() > MAX_NODES) {
                throw new IllegalStateException("Exceeded maximum catalog traversal nodes");
            }
            CatalogSnapshot.LogicalDataNode parent = pending.remove();
            if (!visited.add(parent.iri())) continue;

            for (JsonNode record : fetchAll(parent.iri(), bearerToken,
                    List.of(config.dataToDataRelIri(), config.fieldToDataRelIri()),
                    List.of(config.logicalDataTypeIri(), config.logicalFieldTypeIri()))) {

                String type = typeIri(record);
                String name = requiredText(record, "title");
                String iri = requiredText(record, "iri");

                if (config.logicalDataTypeIri().equals(type)
                        && hasRelation(record, config.dataToDataRelIri())
                        && isDirectChild(parent.name(), name)) {

                    result.addLogicalData(name, iri);
                    result.addLink(new CatalogSnapshot.Link(
                            CatalogSnapshot.Kind.DATA_TO_DATA,
                            parent.name(), parent.iri(), name, iri,
                            config.dataToDataRelIri()));
                    pending.add(new CatalogSnapshot.LogicalDataNode(name, iri));

                } else if (config.logicalFieldTypeIri().equals(type)
                        && hasRelation(record, config.fieldToDataRelIri())) {

                    result.addField(parent.iri(), name, iri);
                    result.addLink(new CatalogSnapshot.Link(
                            CatalogSnapshot.Kind.FIELD_TO_DATA,
                            parent.name(), parent.iri(), name, iri,
                            config.fieldToDataRelIri()));
                }
            }
        }
        return result;
    }

    private ArrayNode fetchAll(String iri, String token,
                               List<String> relationTypes,
                               List<String> resourceTypes) throws Exception {
        ArrayNode collected = json.createArrayNode();
        Set<String> seenCursors = new HashSet<>();
        String cursor = null;

        do {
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

    private static boolean isDirectChild(String parentName, String possibleChild) {
        String prefix = parentName.toLowerCase(Locale.ROOT) + ".";
        String child = possibleChild.toLowerCase(Locale.ROOT);
        if (!child.startsWith(prefix)) return false;
        String suffix = child.substring(prefix.length());
        return !suffix.isEmpty() && suffix.indexOf('.') == -1;
    }
}
