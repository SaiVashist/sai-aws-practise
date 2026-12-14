package someother.other.atlas.model;

import java.util.*;

/**
 * In-memory snapshot of direct Fabric Dataset -> Logical Data and Logical Field -> Logical Data links.
 * Link parentName is an inferred semantic role, not proof of API edge direction.
 * Properties are fetched from GET /v0/metadata/resources/{owner}?iri=...
 */
public final class CatalogSnapshot {
    public enum Kind { DATASET_TO_DATA, FIELD_TO_DATA }

    public record ResourceNode(String name, String iri, Map<String, Object> properties) {
        public ResourceNode {
            name = require(name, "resource name");
            iri = require(iri, "resource IRI");
            properties = Map.copyOf(Objects.requireNonNull(properties, "properties"));
        }
    }

    public record Link(
            Kind kind, String parentName, String parentIri,
            String childName, String childIri, String relationshipIri) {
        public Link {
            Objects.requireNonNull(kind, "kind");
            require(parentIri, "parentIri");
            require(childName, "childName");
            require(childIri, "childIri");
            require(relationshipIri, "relationshipIri");
        }
    }

    private final String datasetIri;
    private final Map<String, ResourceNode> dataByName = new LinkedHashMap<>();
    private final Map<String, Map<String, ResourceNode>> fieldsByParentIri = new LinkedHashMap<>();
    private final Set<Link> links = new LinkedHashSet<>();

    public CatalogSnapshot(String datasetIri) { this.datasetIri = require(datasetIri, "datasetIri"); }
    public String datasetIri() { return datasetIri; }

    public static String key(String name) {
        return require(name, "name").toLowerCase(Locale.ROOT);
    }

    public void addLogicalData(String name, String iri, Map<String, Object> properties) {
        ResourceNode candidate = new ResourceNode(name, iri, properties);
        ResourceNode prior = dataByName.putIfAbsent(key(name), candidate);
        if (prior != null && !prior.iri().equals(iri)) {
            throw new IllegalStateException("Ambiguous Logical Data name across dataset graph: " + name);
        }
    }

    public void addField(String parentIri, String fieldName, String iri,
                         Map<String, Object> properties) {
        require(parentIri, "parentIri");
        ResourceNode candidate = new ResourceNode(fieldName, iri, properties);
        var children = fieldsByParentIri.computeIfAbsent(parentIri, ignored -> new LinkedHashMap<>());
        ResourceNode prior = children.putIfAbsent(key(fieldName), candidate);
        if (prior != null && !prior.iri().equals(iri)) {
            throw new IllegalStateException("Ambiguous Logical Field under parent: " + fieldName);
        }
    }

    public void addLink(Link link) { links.add(Objects.requireNonNull(link, "link")); }
    public ResourceNode data(String name) { return dataByName.get(key(name)); }

    public ResourceNode field(String parentName, String fieldName) {
        ResourceNode parent = data(parentName);
        if (parent == null) return null;
        return fieldsByParentIri.getOrDefault(parent.iri(), Map.of()).get(key(fieldName));
    }

    public boolean hasLink(Kind kind, String parentName,
                           String childName, String relationIri) {
        return links.stream().anyMatch(link ->
                link.kind() == kind
                && Objects.equals(parentName == null ? null : key(parentName),
                                  link.parentName() == null ? null : key(link.parentName()))
                && key(link.childName()).equals(key(childName))
                && link.relationshipIri().equals(relationIri));
    }

    public Collection<ResourceNode> allLogicalData() {
        return Collections.unmodifiableCollection(dataByName.values());
    }
    public List<Link> links() { return List.copyOf(links); }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing " + field);
        return value;
    }
}
