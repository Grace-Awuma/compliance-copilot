package copilot;

/**
 * Marker interface: every actor message implements this, so Akka knows to
 * serialize it with Jackson CBOR (see application.conf).
 */
public interface CborSerializable {
}
