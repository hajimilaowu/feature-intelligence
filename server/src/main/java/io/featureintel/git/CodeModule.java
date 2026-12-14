package io.featureintel.git;

public record CodeModule(long id, long repositoryId, String repositoryName, String path, String name, String kind) {

    public String qualifiedName() {
        return repositoryName + ":" + path;
    }
}
