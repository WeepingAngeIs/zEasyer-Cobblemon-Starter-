package dev.anya.easierstarter.ci;

import dev.anya.easierstarter.EasierStarter;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;
import net.neoforged.fml.ModList;

/** Verifies the real packaged mod supplying this runtime; lives only in the separate CI class directory. */
public final class PackagedArtifactEvidence {
    private PackagedArtifactEvidence() {}

    public static Map<String, Object> verify() throws Exception {
        Path expected = Path.of(required("easierstarter.ci.artifact")).toRealPath();
        String expectedHash = required("easierstarter.ci.artifactSha256");
        if (!expectedHash.matches("[0-9a-f]{64}")) throw new IllegalStateException("Invalid expected artifact SHA-256");
        var modFile = ModList.get().getModFileById(EasierStarter.MOD_ID);
        if (modFile == null) throw new IllegalStateException("Easier Starter was not discovered as a mod");
        Path primary = modFile.getFile().getFilePath().toRealPath();
        if (!primary.equals(expected) || !Files.isRegularFile(primary)) {
            throw new IllegalStateException("Runtime loaded " + primary + " instead of packaged artifact " + expected);
        }
        String actualHash;
        try (var stream = Files.newInputStream(primary)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            for (int read; (read = stream.read(buffer)) != -1; ) digest.update(buffer, 0, read);
            actualHash = HexFormat.of().formatHex(digest.digest());
        }
        if (!expectedHash.equals(actualHash)) throw new IllegalStateException("Runtime artifact SHA-256 mismatch");
        String classEntry = "dev/anya/easierstarter/EasierStarter.class";
        try (ZipFile archive = new ZipFile(primary.toFile()); var resource = EasierStarter.class.getResourceAsStream("EasierStarter.class")) {
            if (archive.stream().anyMatch(entry -> entry.getName().startsWith("dev/anya/easierstarter/ci/"))) {
                throw new IllegalStateException("CI classes leaked into the distributable");
            }
            var entry = archive.getEntry(classEntry);
            if (resource == null || entry == null) throw new IllegalStateException("Runtime addon class resource missing");
            try (var packagedClass = archive.getInputStream(entry)) {
                if (!Arrays.equals(resource.readAllBytes(), packagedClass.readAllBytes())) {
                    throw new IllegalStateException("Runtime addon class resource differs from the packaged entry");
                }
            }
        }
        String[] classpath = System.getProperty("java.class.path", "").split(Pattern.quote(File.pathSeparator));
        for (String excluded : required("easierstarter.ci.excludedRoots").split(Pattern.quote(File.pathSeparator))) {
            Path forbidden = Path.of(excluded).toAbsolutePath().normalize();
            for (String entry : classpath) {
                if (!entry.isEmpty() && Path.of(entry).toAbsolutePath().normalize().equals(forbidden)) {
                    throw new IllegalStateException("Loose production output remained on runtime classpath: " + forbidden);
                }
            }
        }
        Path probes = Path.of(required("easierstarter.ci.probeRoot")).toRealPath();
        long helperCount;
        try (var files = Files.walk(probes)) {
            var regular = files.filter(Files::isRegularFile).toList();
            for (Path file : regular) {
                String relative = probes.relativize(file).toString().replace(File.separatorChar, '/');
                if (!relative.startsWith("dev/anya/easierstarter/ci/") || !relative.endsWith(".class") || Files.isSymbolicLink(file)) {
                    throw new IllegalStateException("Non-CI file in supplemental probe directory: " + file);
                }
            }
            helperCount = regular.size();
        }
        if (helperCount == 0) throw new IllegalStateException("Supplemental CI classes are missing");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("primaryFile", primary.toString());
        result.put("sha256", actualHash);
        result.put("bytes", Files.size(primary));
        result.put("productionClassResourceMatchesJar", true);
        result.put("looseProductionOutputsAbsent", true);
        result.put("ciClassesExcludedFromJar", true);
        result.put("supplementalCiClassCount", helperCount);
        result.put("runtimeMode", "Packaged addon JAR plus CI-only classes in a NeoForge development launch");
        return result;
    }

    private static String required(String name) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing packaged-run property: " + name);
        return value;
    }
}
