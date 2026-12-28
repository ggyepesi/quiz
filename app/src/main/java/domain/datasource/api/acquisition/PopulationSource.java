package domain.datasource.api.acquisition;

/**
 * The source record that nominated an instance for a configured population. A provider
 * hands it over with the acquired identities; the instance keeps it as provenance.
 */
public record PopulationSource(String provenance, String id, String label, String url, String fallbackName,
                               String citedPassage) {
    public PopulationSource(String provenance, String id, String label, String url) {
        this(provenance, id, label, url, null);
    }

    public PopulationSource(String provenance, String id, String label, String url, String fallbackName) {
        this(provenance, id, label, url, fallbackName, null);
    }
}
