package domain.datasource.api;

/** Where a datasource operation may be bound in a domain model. */
public enum BindingScope {
    CLASS_IDENTITY("Class identity"),
    CLASS_POPULATION("Class population"),
    GROUP_POPULATION("Group population"),
    CLASS_NAMES("Instance names"),
    FIELD_VALUE("Field values"),
    ON_DEMAND_FIELD("On demand field"),
    /** Reserved for an explicit cross-source identity/join declaration. No standard
     * provider offers one yet; keeping the scope makes that future contract distinct
     * from class identity rather than encoding joins as field recipes. */
    SOURCE_CORRESPONDENCE("Instance source correspondence"),
    /** Evidence attached to a retrieved source document rather than a model field. */
    DOCUMENT_EVIDENCE("Document evidence");

    private final String label;
    BindingScope(String label) { this.label = label; }
    public String label() { return label; }
}
