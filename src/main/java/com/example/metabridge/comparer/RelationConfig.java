package someother.other.atlas.getExistingAndCompare;

import java.util.HashSet;
import java.util.Set;

/**
 * Set actual catalog IRIs using Lambda configuration / Technical Reference.
 * Unknown property IRIs stay null: those properties are NOT compared, and the
 * decision engine reports a warning instead of inventing mappings.
 */
public record RelationConfig(
        String owner,
        String logicalDataTypeIri,
        String logicalFieldTypeIri,
        String datasetToDataRelIri,
        String fieldToDataRelIri,
        String descriptionPropertyIri,
        String dataTypePropertyIri,
        String mandatoryPropertyIri,
        String maxLengthPropertyIri,
        String tagsPropertyIri) {

    public RelationConfig {
        require(owner, "owner");
        require(logicalDataTypeIri, "logicalDataTypeIri");
        require(logicalFieldTypeIri, "logicalFieldTypeIri");
        require(datasetToDataRelIri, "datasetToDataRelIri");
        require(fieldToDataRelIri, "fieldToDataRelIri");

        // Two different field properties must never be mapped to the same IRI.
        Set<String> configured = new HashSet<>();
        for (String iri : new String[]{descriptionPropertyIri, dataTypePropertyIri,
                mandatoryPropertyIri, maxLengthPropertyIri, tagsPropertyIri}) {
            if (enabled(iri) && !configured.add(iri)) {
                throw new IllegalArgumentException("Duplicate configured property IRI: " + iri);
            }
        }
    }

    public static RelationConfig fromEnvironment() {
        return new RelationConfig(
                System.getenv("DATAWORLD_OWNER"),
                System.getenv("LOGICAL_DATA_TYPE_IRI"),
                System.getenv("LOGICAL_FIELD_TYPE_IRI"),
                System.getenv("DATASET_TO_DATA_REL_IRI"),
                System.getenv("FIELD_TO_DATA_REL_IRI"),
                System.getenv("DESCRIPTION_PROPERTY_IRI"),
                System.getenv("DATA_TYPE_PROPERTY_IRI"),
                System.getenv("MANDATORY_PROPERTY_IRI"),
                System.getenv("MAX_LENGTH_PROPERTY_IRI"),
                System.getenv("TAGS_PROPERTY_IRI"));
    }

    public static boolean enabled(String value) {
        return value != null && !value.isBlank();
    }

    private static void require(String value, String key) {
        if (!enabled(value)) throw new IllegalArgumentException("Missing configuration: " + key);
    }
}
