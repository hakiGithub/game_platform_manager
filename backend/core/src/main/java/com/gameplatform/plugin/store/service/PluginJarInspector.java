package com.gameplatform.plugin.store.service;

import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.model.PluginStoreModels.CandidateJar;
import com.gameplatform.plugin.store.model.PluginStoreModels.DependencySpec;
import org.pf4j.DefaultVersionManager;
import org.pf4j.PluginDependency;
import org.pf4j.VersionManager;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 只读解析候选 JAR 的 PF4J 描述符与摘要，绝不加载插件类（ADR-0038）。
 */
@Component
public class PluginJarInspector {

    private static final int MAX_DESCRIPTOR_BYTES = 64 * 1024;
    private static final String PF4J_VERSION = "3.10.0";
    private final VersionManager versionManager = new DefaultVersionManager();

    public CandidateJar inspect(Path jar) {
        if (!Files.isRegularFile(jar)) {
            throw new PluginStoreException("候选 JAR 文件不存在");
        }
        DescriptorValues values;
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            Properties properties = readProperties(zip);
            Manifest manifest = readManifest(zip);
            String id = firstNonBlank(prop(properties, "plugin.id"), manifestAttribute(manifest, "Plugin-Id"));
            String version = firstNonBlank(prop(properties, "plugin.version"), manifestAttribute(manifest, "Plugin-Version"));
            String pluginClass = firstNonBlank(prop(properties, "plugin.class"), manifestAttribute(manifest, "Plugin-Class"));
            String description = firstNonBlank(prop(properties, "plugin.description"),
                    manifestAttribute(manifest, "Plugin-Description"));
            String provider = firstNonBlank(prop(properties, "plugin.provider"), manifestAttribute(manifest, "Plugin-Provider"));
            String requires = firstNonBlank(prop(properties, "plugin.requires"), manifestAttribute(manifest, "Plugin-Requires"));
            String rawDependencies = firstNonBlank(prop(properties, "plugin.dependencies"),
                    manifestAttribute(manifest, "Plugin-Dependencies"));
            values = new DescriptorValues(id, version, pluginClass, description, provider, requires, rawDependencies);
        } catch (PluginStoreException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new PluginStoreException("候选文件不是有效的 JAR/ZIP，无法读取 PF4J 描述符");
        }
        if (isBlank(values.id) || isBlank(values.version) || isBlank(values.pluginClass)) {
            throw new PluginStoreException("JAR 缺少 PF4J 必填描述符 plugin.id、plugin.version 或 plugin.class");
        }
        if (!isBlank(values.requires)) {
            try {
                if (!versionManager.checkVersionConstraint(PF4J_VERSION, values.requires.trim())) {
                    throw new PluginStoreException("插件要求 PF4J " + values.requires + "，当前平台为 " + PF4J_VERSION + "，不兼容");
                }
            } catch (PluginStoreException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new PluginStoreException("插件声明的 PF4J 版本约束无效: " + values.requires);
            }
        }
        List<DependencySpec> dependencies = parseDependencies(values.rawDependencies);
        try {
            long size = Files.size(jar);
            String sha256 = sha256(jar);
            return new CandidateJar(values.id.trim(), values.version.trim(), values.pluginClass.trim(),
                    isBlank(values.description) ? values.id.trim() : values.description.trim(),
                    values.provider, values.requires, dependencies, sha256, size, jar);
        } catch (IOException e) {
            throw new PluginStoreException("无法计算候选 JAR 摘要");
        }
    }

    private static Properties readProperties(ZipFile zip) throws IOException {
        ZipEntry entry = zip.getEntry("plugin.properties");
        if (entry == null || entry.isDirectory()) {
            return new Properties();
        }
        byte[] bytes = readLimited(zip.getInputStream(entry));
        if (bytes == null) {
            throw new PluginStoreException("JAR 内 plugin.properties 超过 64 KiB，拒绝解析");
        }
        Properties props = new Properties();
        try (InputStreamReader reader = new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            props.load(reader);
        }
        return props;
    }

    private static Manifest readManifest(ZipFile zip) throws IOException {
        ZipEntry entry = zip.getEntry("META-INF/MANIFEST.MF");
        if (entry == null || entry.isDirectory()) {
            return null;
        }
        byte[] bytes = readLimited(zip.getInputStream(entry));
        if (bytes == null) {
            throw new PluginStoreException("JAR 内 MANIFEST.MF 超过 64 KiB，拒绝解析");
        }
        return new Manifest(new ByteArrayInputStream(bytes));
    }

    private static byte[] readLimited(InputStream in) throws IOException {
        try (InputStream input = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > MAX_DESCRIPTOR_BYTES) {
                    return null;
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        }
    }

    private List<DependencySpec> parseDependencies(String raw) {
        if (isBlank(raw)) {
            return List.of();
        }
        List<DependencySpec> result = new ArrayList<>();
        for (String token : raw.split(",")) {
            String item = token.trim();
            if (item.isEmpty()) {
                continue;
            }
            try {
                PluginDependency dependency = new PluginDependency(item);
                if (isBlank(dependency.getPluginId())) {
                    throw new IllegalArgumentException("empty plugin id");
                }
                result.add(new DependencySpec(dependency.getPluginId(), dependency.getPluginVersionSupport(),
                        dependency.isOptional()));
            } catch (RuntimeException e) {
                throw new PluginStoreException("插件依赖声明无效: " + item);
            }
        }
        return List.copyOf(result);
    }

    private static String prop(Properties properties, String key) {
        return properties == null ? null : properties.getProperty(key);
    }

    private static String manifestAttribute(Manifest manifest, String name) {
        if (manifest == null) {
            return null;
        }
        Attributes attributes = manifest.getMainAttributes();
        for (String key : List.of(name, name.toLowerCase(Locale.ROOT))) {
            String value = attributes.getValue(key);
            if (!isBlank(value)) {
                return value;
            }
        }
        return null;
    }

    private static String firstNonBlank(String first, String second) {
        return !isBlank(first) ? first : second;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String sha256(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private record DescriptorValues(String id, String version, String pluginClass, String description,
                                    String provider, String requires, String rawDependencies) {
    }
}
