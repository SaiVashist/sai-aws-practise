package someother.other.atlas.model;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A COMPLETE, read-only view of the managed relationship graph reachable
 * from one Fabric Dataset. Relation direction is NOT inferred from API records:
 * parent/child here are semantic roles established by traversal + name rules.
 */
public final class CatalogSnapshot {

    public enum Kind { DATASET_TO_DATA, DATA_TO_DATA, FIELD_TO_DATA }

    public record LogicalDataNode(String name, String iri) {}
    public record LogicalFieldNode(String name, String iri) {}

    public record Link(
            Kind kind,
            String parentName,  // null for the Fabric Dataset
            String parentIri,
            String childName,
            String childIri,
            String relationshipIri) {}

    private final String datasetIri;
    private final Map<String, LogicalDataNode> dataByName = new LinkedHashMap<>();
    private final Map<String, Map<String, LogicalFieldNode>> fieldsByParentIri =
            new LinkedHashMap<>();
    private final Set<Link> links = new LinkedHashSet<>();

    public CatalogSnapshot(String datasetIri) {
        this.datasetIri = require(datasetIri, "datasetIri");
    }

    public String datasetIri() { return datasetIri; }

    public static String key(String value) {
        return require(value, "name").toLowerCase(Locale.ROOT);
    }

    public void addLogicalData(String name, String iri) {
        LogicalDataNode value = new LogicalDataNode(require(name, "name"), require(iri, "iri"));
        LogicalDataNode existing = dataByName.putIfAbsent(key(name), value);
        if (existing != null && !Objects.equals(existing.iri(), iri)) {
            throw new IllegalStateException("Duplicate Logical Data name in catalog graph: " + name);
        }
    }

    public void addField(String parentIri, String name, String fieldIri) {
        require(parentIri, "parentIri");
        LogicalFieldNode value = new LogicalFieldNode(require(name, "fieldName"), require(fieldIri, "fieldIri"));
        var fields = fieldsByParentIri.computeIfAbsent(parentIri, ignored -> new LinkedHashMap<>());
        LogicalFieldNode existing = fields.putIfAbsent(key(name), value);
        if (existing != null && !Objects.equals(existing.iri(), fieldIri)) {
            throw new IllegalStateException("Duplicate field name under a Logical Data: " + name);
        }
    }

    public void addLink(Link link) {
        Objects.requireNonNull(link, "link");
        require(link.parentIri(), "parentIri");
        require(link.childIri(), "childIri");
        require(link.relationshipIri(), "relationshipIri");
        links.add(link);
    }

    public LogicalDataNode data(String name) {
        return dataByName.get(key(name));
    }

    public LogicalFieldNode field(String parentName, String fieldName) {
        LogicalDataNode parent = data(parentName);
        if (parent == null) return null;
        return fieldsByParentIri.getOrDefault(parent.iri(), Map.of()).get(key(fieldName));
    }

    public boolean hasLink(Kind kind, String parentName, String childName, String relationshipIri) {
        return links.stream().anyMatch(link ->
                link.kind() == kind
                && Objects.equals(parentName == null ? null : key(parentName),
                                  link.parentName() == null ? null : key(link.parentName()))
                && key(link.childName()).equals(key(childName))
                && link.relationshipIri().equals(relationshipIri));
    }

    public Collection<LogicalDataNode> allLogicalData() {
        return Collections.unmodifiableCollection(dataByName.values());
    }

    public List<Link> links() {
        return List.copyOf(links);
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing " + field);
        }
        return value;
    }
}
