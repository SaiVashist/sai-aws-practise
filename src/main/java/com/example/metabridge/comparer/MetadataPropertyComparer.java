package someother.other.atlas.getExistingAndCompare;

import someother.other.atlas.model.CatalogSnapshot;
import someother.other.atlas.model.ComparisonPlan;
import someother.other.atlas.model.LogicalData;
import someother.other.atlas.model.LogicalField;

import java.math.BigDecimal;
import java.util.*;

/** Pure property comparison: original parser models are never mutated. */
final class MetadataPropertyComparer {
    private final RelationConfig config;

    MetadataPropertyComparer(RelationConfig config) { this.config = config; }

    List<ComparisonPlan.PropertyChange> dataChanges(
            LogicalData desired, CatalogSnapshot.ResourceNode current,
            Set<String> warnings) {
        List<ComparisonPlan.PropertyChange> changes = new ArrayList<>();
        addDiff(changes, warnings, current, "description",
                config.descriptionPropertyIri(), desired.description(), Kind.STRING);
        return List.copyOf(changes);
    }

    List<ComparisonPlan.PropertyChange> fieldChanges(
            LogicalField desired, CatalogSnapshot.ResourceNode current,
            Set<String> warnings) {
        List<ComparisonPlan.PropertyChange> changes = new ArrayList<>();
        addDiff(changes, warnings, current, "description",
                config.descriptionPropertyIri(), desired.description(), Kind.STRING);
        addDiff(changes, warnings, current, "dataType",
                config.dataTypePropertyIri(), desired.dataType(), Kind.DATA_TYPE);
        addDiff(changes, warnings, current, "mandatory",
                config.mandatoryPropertyIri(), desired.mandatory(), Kind.BOOLEAN);
        addDiff(changes, warnings, current, "maxLength",
                config.maxLengthPropertyIri(), desired.maxLength(), Kind.INTEGER);
        addDiff(changes, warnings, current, "tags",
                config.tagsPropertyIri(), desired.tags(), Kind.TAGS);
        return List.copyOf(changes);
    }

    private enum Kind { STRING, DATA_TYPE, BOOLEAN, INTEGER, TAGS }

    private static void addDiff(
            List<ComparisonPlan.PropertyChange> changes, Set<String> warnings,
            CatalogSnapshot.ResourceNode current,
            String name, String iri, Object desired, Kind kind) {

        // Parser currently collapses absent values to null (and absent tags to []).
        // Never interpret those as a request to erase existing catalog metadata.
        if (desired == null || kind == Kind.TAGS && desired instanceof Collection<?> c && c.isEmpty()) {
            return;
        }
        if (kind == Kind.STRING && desired instanceof String s && s.isBlank()) {
            warnings.add("Blank source description ignored (clearing needs an explicit separate rule).");
            return;
        }
        if (!RelationConfig.enabled(iri)) {
            warnings.add("Unconfigured data.world property IRI for '" + name
                    + "'; comparison skipped until Technical Reference is confirmed.");
            return;
        }

        Object previous = current.properties().get(iri);
        Object normalizedDesired;
        Object normalizedCurrent;
        try {
            normalizedDesired = normalize(kind, desired);
            normalizedCurrent = previous == null ? null : normalize(kind, previous);
        } catch (IllegalArgumentException ex) {
            warnings.add("Property '" + name + "' of " + current.name()
                    + " has an unsupported value shape; UPDATE skipped: " + ex.getMessage());
            return;
        }
        if (!Objects.equals(normalizedCurrent, normalizedDesired)) {
            changes.add(new ComparisonPlan.PropertyChange(name, iri, previous, desired));
        }
    }

    private static Object normalize(Kind kind, Object value) {
        return switch (kind) {
            case STRING -> text(value, "description");
            case DATA_TYPE -> text(value, "dataType").toLowerCase(Locale.ROOT);
            case BOOLEAN -> bool(value);
            case INTEGER -> integer(value);
            case TAGS -> tags(value);
        };
    }

    private static String text(Object value, String field) {
        if (!(value instanceof String s)) {
            throw new IllegalArgumentException(field + " must be string");
        }
        return s;
    }

    private static Boolean bool(Object value) {
        if (value instanceof Boolean b) return b;
        if (value instanceof String s) {
            if (s.equalsIgnoreCase("true")) return true;
            if (s.equalsIgnoreCase("false")) return false;
        }
        throw new IllegalArgumentException("mandatory must be Boolean or true/false text");
    }

    private static Long integer(Object value) {
        try {
            BigDecimal number;
            if (value instanceof Number n) number = new BigDecimal(n.toString());
            else if (value instanceof String s) number = new BigDecimal(s);
            else throw new NumberFormatException();
            return number.longValueExact();
        } catch (ArithmeticException | NumberFormatException ex) {
            throw new IllegalArgumentException("maxLength must be integral", ex);
        }
    }

    private static Set<String> tags(Object value) {
        Collection<?> list;
        if (value instanceof Collection<?> c) list = c;
        else if (value instanceof String s && !s.startsWith("[")) list = List.of(s);
        else throw new IllegalArgumentException("tags must be string/list of strings");
        Set<String> normalized = new HashSet<>();
        for (Object item : list) {
            if (!(item instanceof String s)) {
                throw new IllegalArgumentException("tags must contain only strings");
            }
            normalized.add(s);
        }
        return Set.copyOf(normalized); // Only comparison is order-independent; action retains original list.
    }
}
