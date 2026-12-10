package someother.other.atlas.getExistingAndCompare;

/**
 * All values are taken from the actual catalog Technical Reference.
 * No internal IRIs or credentials are stored in source control.
 */
public record RelationConfig(
        String owner,
        String logicalDataTypeIri,
        String logicalFieldTypeIri,
        String datasetToDataRelIri,
        String dataToDataRelIri,
        String fieldToDataRelIri) {

    public RelationConfig {
        require(owner, "owner");
        require(logicalDataTypeIri, "logicalDataTypeIri");
        require(logicalFieldTypeIri, "logicalFieldTypeIri");
        require(datasetToDataRelIri, "datasetToDataRelIri");
        require(dataToDataRelIri, "dataToDataRelIri");
        require(fieldToDataRelIri, "fieldToDataRelIri");
    }

    public static RelationConfig fromEnvironment() {
        return new RelationConfig(
                System.getenv("DATAWORLD_OWNER"),
                System.getenv("LOGICAL_DATA_TYPE_IRI"),
                System.getenv("LOGICAL_FIELD_TYPE_IRI"),
                System.getenv("DATASET_TO_DATA_REL_IRI"),
                System.getenv("DATA_TO_DATA_REL_IRI"),
                System.getenv("FIELD_TO_DATA_REL_IRI"));
    }

    private static void require(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing configuration: " + label);
        }
    }
}
