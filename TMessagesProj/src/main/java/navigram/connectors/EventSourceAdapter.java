package navigram.connectors;

/**
 * Common interface for lawful, non-scraping event source adapters.
 */
public interface EventSourceAdapter {
    String getSourceId();
    void emit(EventEnvelope envelope);
}
