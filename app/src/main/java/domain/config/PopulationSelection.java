package domain.config;

import domain.datasource.schema.FieldType;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.ArrayList;
import java.util.List;

/** A named, persisted set of instances of one declared class. The QIDs are stable
 * datasource identities; the selection does not duplicate the instance objects. */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
@JsonIgnoreProperties(ignoreUnknown = true)
public class PopulationSelection extends Selection {

    private String className = "";
    private final List<String> instanceQids = new ArrayList<>();
    @JsonInclude(JsonInclude.Include.NON_DEFAULT)
    private boolean publishInstances;
    private String omitMembersListedIn = "";

    public PopulationSelection() {
        super();
        kind(Kind.POPULATION);
    }

    public PopulationSelection(String name) {
        super(name, Kind.POPULATION);
    }

    public String className() {
        return className == null ? "" : className;
    }

    public void className(String value) {
        className = value == null ? "" : value.trim();
    }

    public List<String> instanceQids() {
        return instanceQids;
    }

    public void instanceQids(List<String> values) {
        instanceQids.clear();
        addQids(instanceQids, values);
    }

    public boolean publishInstances() { return publishInstances; }

    public void publishInstances(boolean value) { publishInstances = value; }

    public String omitMembersListedIn() { return omitMembersListedIn; }

    public void omitMembersListedIn(String field) {
        omitMembersListedIn = field == null ? "" : field.trim();
    }

    public List<String> memberReferenceFields(GeneratedProjectModel project) {
        var type = project.findClass(className());
        return type == null ? List.of() : type.effectiveFields(project).stream()
                .filter(field -> field.type() == FieldType.ENTITY
                        && !field.entityClassName().isBlank())
                .map(GeneratedFieldModel::name).toList();
    }

    public boolean publishesInstances(GeneratedProjectModel project) {
        var clazz = project.findClass(className());
        return clazz != null && (publishInstances || clazz.materializedByTransformation());
    }

    @Override
    public boolean isConfigured() {
        return !name().isBlank() && !className().isBlank()
                && (publishInstances || !instanceQids.isEmpty());
    }

    @Override
    public PopulationSelection copy() {
        PopulationSelection c = new PopulationSelection(name());
        copyIdentityTo(c);
        c.className = className;
        c.instanceQids.addAll(instanceQids);
        c.publishInstances = publishInstances;
        c.omitMembersListedIn = omitMembersListedIn;
        return c;
    }
}
