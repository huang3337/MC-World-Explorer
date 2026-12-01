package com.mcworldexplorer.sdk;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Summary of files and geometry written by {@link WavefrontObjExporter}.
 *
 * @param objFile       exported {@code .obj} geometry file
 * @param mtlFile       exported {@code .mtl} material library file
 * @param textureFile   optional baked {@code _atlas.png} texture atlas (present when textured faces exist)
 * @param vertexCount   number of written {@code v} vertex positions
 * @param faceCount     number of written triangular {@code f} faces
 * @param materialCount number of material definitions written to the {@code .mtl} file
 */
public record ObjExportResult(
        Path objFile,
        Path mtlFile,
        Optional<Path> textureFile,
        int vertexCount,
        int faceCount,
        int materialCount) implements SceneExportResult {
    public ObjExportResult {
        Objects.requireNonNull(objFile, "objFile");
        Objects.requireNonNull(mtlFile, "mtlFile");
        Objects.requireNonNull(textureFile, "textureFile");
        if (vertexCount < 0 || faceCount < 0 || materialCount < 0) {
            throw new IllegalArgumentException("export counts must not be negative");
        }
    }

    @Override
    public SceneExportFormat format() {
        return SceneExportFormat.WAVEFRONT_OBJ;
    }

    @Override
    public Path primaryFile() {
        return objFile;
    }

    @Override
    public List<Path> auxiliaryFiles() {
        return textureFile.isPresent() ? List.of(mtlFile, textureFile.get()) : List.of(mtlFile);
    }

    @Override
    public Optional<Path> metadataFile() {
        return Optional.empty();
    }
}
