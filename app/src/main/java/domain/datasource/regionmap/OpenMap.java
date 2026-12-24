package domain.datasource.regionmap;

import domain.datasource.api.DatasourceProvider;
import domain.datasource.api.MapViewOperation;
import domain.datasource.api.ParameterDescriptor;
import domain.datasource.api.SourceRuntimeServices;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

/** Read-only map views over saved catalogue records. */
public final class OpenMap implements DatasourceProvider {
    public static final String ID = "OpenMap";
    public static final String CONSTELLATION = "constellation";
    public static final String IAU_ABBREVIATION = "iauAbbreviation";

    @Override public String id() { return ID; }
    @Override public String displayName() { return "OpenMap"; }
    @Override public List<MapViewOperation> operations() { return List.of(new Constellation()); }

    public static MapViewOperation.Result constellation(String iauAbbreviation, RegionMapCatalogue.Loader loader)
            throws IOException {
        var catalogue = loader.load(RegionMapCatalogue.IAU_WHOLE_SKY);
        var boundary = catalogue.region(iauAbbreviation);
        if (boundary == null) return null;
        var record = new MapViewOperation.RecordLink(RegionMapCatalogue.IAU_WHOLE_SKY,
                catalogue.regionClass(), boundary.id());
        var source = new MapViewOperation.Source(RegionMapCatalogue.IAU_WHOLE_SKY, boundary.sourceUrl(), record);
        var background = new MapViewOperation.Background(catalogue.backgroundImage(), catalogue.width(), catalogue.height());
        var area = new MapViewOperation.Area(boundary.fillPath(), boundary.boundaryPath());
        var fields = new java.util.LinkedHashMap<String, Object>();
        fields.put("abbreviation", boundary.id());
        if (boundary.sourceUrl() != null) fields.put("source", boundary.sourceUrl());
        return new MapViewOperation.Result("0 0 " + catalogue.width() + " " + catalogue.height(),
                background, List.of(), area, null, null, List.of(), source, null)
                .withInstanceFields(fields, List.of());
    }

    private record Constellation() implements MapViewOperation {
        @Override public String id() { return CONSTELLATION; }
        @Override public String displayName() { return ID + "." + CONSTELLATION; }
        @Override public Optional<ParameterDescriptor> fieldArgument() {
            return Optional.of(new ParameterDescriptor(IAU_ABBREVIATION, "IAU abbreviation", ParameterDescriptor.Kind.MODEL_FIELD,
                    true, "", List.of(), "The saved field holding the IAU constellation abbreviation."));
        }
        @Override public List<InstanceField> instanceFields() {
            return List.of(new InstanceField("map", ResultFieldKind.IMAGE),
                    new InstanceField("abbreviation", ResultFieldKind.TEXT),
                    new InstanceField("source", ResultFieldKind.LINK));
        }

        @Override public Result open(String abbreviation, SourceRuntimeServices services) throws IOException {
            return constellation(abbreviation, services.require(ID, RegionMapCatalogue.Loader.class));
        }
    }
}
