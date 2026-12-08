package domain.testing;

import aux.FlexibleDate;
import domain.group.ViewableGroup;
import domain.provenance.ManualEntity;
import language.Language;
import objectview.annotations.DisplayField;
import objectview.annotations.Reference;
import objectview.media.ImagePane;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Reflective fixture for field shapes, inheritance, and legacy snapshot conversion tests. */
public class State extends ManualEntity {
    @DisplayField private final String name;
    private final List<ImagePane> flagVersions = new ArrayList<>();
    private final List<ImagePane> armsVersions = new ArrayList<>();
    private final List<ImagePane> shapeVersions = new ArrayList<>();
    @Reference private final Map<String, ViewableGroup> groups = new TreeMap<>();
    private final Set<String> currencies = new TreeSet<>();
    private final Set<String> capitals = new TreeSet<>();
    @Reference private final List<Language> languages = new ArrayList<>();

    public State(String name) {
        this.name = name;
    }

    @Override public String getIdentifier() { return name; }
    @Override public String getDisplayName() { return name; }

    public List<Language> getLanguages() { return languages; }

    public void addGroup(ViewableGroup group) {
        groups.put(group.getIdentifier(), group);
    }

    public static final class USState extends State {
        private FlexibleDate admissionDate;

        public USState(String name) {
            super(name);
        }

        public void setAdmissionDate(FlexibleDate admissionDate) {
            this.admissionDate = admissionDate;
        }
    }
}
