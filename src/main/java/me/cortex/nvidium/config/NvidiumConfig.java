package me.cortex.nvidium.config;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import me.cortex.nvidium.Nvidium;
import net.neoforged.fml.loading.FMLPaths;

import java.io.FileReader;
import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;

public class NvidiumConfig {
    //The options
    public boolean enable_temporal_coherence = true;
    public int max_geometry_memory = 2048;
    public boolean automatic_memory = true;

    public int region_keep_distance = 32;

    public boolean render_fog = true;
    public boolean use_sodium_vertex_format = false;
    public boolean cull_degenerate_triangles = true;
    public boolean use_nv_fragment_shader_barycentric = true;

    public TranslucencySortingLevel translucency_sorting_level = TranslucencySortingLevel.SODIUM;

    public StatisticsLoggingLevel statistics_level = StatisticsLoggingLevel.NONE;


    private static final Gson GSON = new GsonBuilder()
            .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
            .setPrettyPrinting()
            .excludeFieldsWithModifiers(Modifier.PRIVATE)
            .create();

    private NvidiumConfig() {}
    public static NvidiumConfig loadOrCreate() {
        return loadOrCreate(getConfigPath());
    }

    public static NvidiumConfig loadOrCreate(Path path) {
        if (Files.exists(path)) {
            try (FileReader reader = new FileReader(path.toFile())) {
                NvidiumConfig parsed = GSON.fromJson(reader, NvidiumConfig.class);
                if (parsed != null) {
                    return parsed;
                }
            } catch (IOException | RuntimeException e) {
                Nvidium.LOGGER.error("Could not parse config", e);
            }
        }
        return new NvidiumConfig();
    }

    public void save() {
        save(getConfigPath());
    }

    public void save(Path path) {
        //Unsafe, todo: fixme! needs to be atomic!
        try {
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(path, GSON.toJson(this));
        } catch (IOException e) {
            Nvidium.LOGGER.error("Failed to write config file", e);
        }
    }

    private static Path resolveConfigDir() {
        String override = System.getProperty("nvidium.configDir");
        if (override != null && !override.isBlank()) {
            return Path.of(override);
        }
        try {
            Path fmlConfigDir = FMLPaths.CONFIGDIR.get();
            if (fmlConfigDir != null) {
                return fmlConfigDir;
            }
        } catch (Throwable ignored) {
            // FMLPaths is unavailable outside NeoForge bootstrap (e.g. unit tests)
        }
        return Path.of("config");
    }

    private static Path getConfigPath() {
        return resolveConfigDir().resolve("nvidium-config.json");
    }
}
