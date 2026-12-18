package domain.datasource.api.acquisition;

/**
 * The source record that nominated an instance for a configured population. A provider
 * hands it over with the acquired identities; the instance keeps it as provenance.
 */
public record PopulationSource(String provenance, String id, String label, String url) { }
