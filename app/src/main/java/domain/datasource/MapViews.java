package domain.datasource;

import domain.datasource.api.SourceRuntimeServices;
import domain.datasource.naturalearth.NaturalEarthData;
import domain.datasource.naturalearth.NaturalEarthDatasourceProvider;
import domain.datasource.regionmap.OpenMap;
import domain.datasource.regionmap.RegionMapCatalogue;

/** The local data available to registered map methods when browsing cards. */
public final class MapViews {
    private MapViews() { }

    public static SourceRuntimeServices services(NaturalEarthData earth, SettlementMapPoints settlements,
            RegionMapCatalogue.Loader regions) {
        return SourceRuntimeServices.builder()
                .put(OpenMap.ID, RegionMapCatalogue.Loader.class, regions)
                .put(NaturalEarthDatasourceProvider.ID, NaturalEarthData.class, earth)
                .put(NaturalEarthDatasourceProvider.ID, SettlementMapPoints.class, settlements)
                .build();
    }
}
