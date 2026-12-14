package io.featureintel.shared;

/** Confirmation state of a record. Re-inference never overwrites CONFIRMED or REJECTED records. */
public enum Confirmation {
    INFERRED,
    CONFIRMED,
    REJECTED;

    public boolean isUserDecided() {
        return this != INFERRED;
    }
}
