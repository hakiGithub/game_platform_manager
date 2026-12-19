package com.gameplatform.plugin.store.service;

import com.gameplatform.plugin.store.PluginPackageRejectedException;
import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.model.PluginStoreModels.CandidateJar;
import com.gameplatform.plugin.store.model.PluginStoreModels.DependencySpec;
import org.pf4j.PluginDependency;
import org.springframework.asm.ClassReader;
import org.springframework.asm.ClassVisitor;
import org.springframework.asm.Opcodes;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * GamePlatform 平台插件包的静态规范校验器（ADR-0039）。只读 ZIP/class 字节，不加载或执行任何插件类。
 */
@Component
public class PluginJarInspector {

    public static final int VALIDATOR_VERSION = 1;

    private static final int MAX_DESCRIPTOR_BYTES = 64 * 1024;
    private static final int MAX_EXTENSIONS_INDEX_BYTES = 256 * 1024;
    private static final int MAX_CLASS_BYTES = 8 * 1024 * 1024;
    private static final String PLUGIN_CLASS = "org/pf4j/Plugin";
    private static final String EXTENSION_ANNOTATION = "Lorg/pf4j/Extension;";
    private static final String GAME_EXTENSION_INTERFACE =
            "com/gameplatform/plugin/extension/GameEnhancementExtension";
    private static final String PLUGIN_WRAPPER_CTOR = "(Lorg/pf4j/PluginWrapper;)V";
    private static final Pattern PLUGIN_ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]{0,99}$");
    private static final Pattern VERSION = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._+~-]{0,63}$");
    private static final Pattern JAVA_NAME =
            Pattern.compile("^[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*$");
    private static final Pattern GAME_CODE = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,99}$");

    public CandidateJar inspect(Path jar) {
        if (!Files.isRegularFile(jar)) {
            throw new PluginStoreException("候选 JAR 文件不存在");
        }
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            Properties props = requiredProperties(zip);
            String id = requiredValue(props, "plugin.id", "DESCRIPTOR_INVALID", "plugin.properties 缺少 plugin.id");
            validatePluginId(id);
            String version = requiredValue(props, "plugin.version", "DESCRIPTOR_INVALID", "plugin.properties 缺少 plugin.version");
            if (!VERSION.matcher(version).matches()) {
                reject("VERSION_INVALID", "plugin.version 格式无效或超过 64 字符");
            }
            String pluginClass = requiredValue(props, "plugin.class", "DESCRIPTOR_INVALID", "plugin.properties 缺少 plugin.class");
            if (!JAVA_NAME.matcher(pluginClass).matches()) {
                reject("CLASS_INVALID", "plugin.class 不是合法的 Java 类名");
            }
            ClassInfo mainClass = readRequiredClass(zip, pluginClass, "CLASS_NOT_FOUND", "plugin.class 指向的类不在 JAR 中");
            if (mainClass.isInterface || mainClass.isAbstract) {
                reject("PLUGIN_NOT_CONCRETE", "plugin.class 必须是具体的 PF4J Plugin 子类");
            }
            if (!extendsPlugin(zip, mainClass, new HashSet<>())) {
                reject("CLASS_NOT_PLUGIN", "plugin.class 必须继承 org.pf4j.Plugin");
            }
            if (!mainClass.constructors.contains(PLUGIN_WRAPPER_CTOR)) {
                reject("CONSTRUCTOR_MISSING", "plugin.class 缺少 (PluginWrapper) 构造器");
            }

            List<String> indexed = readExtensionIndex(zip);
            if (indexed.size() != 1) {
                reject("EXTENSION_COUNT", "平台插件必须恰好声明一个 GameEnhancementExtension 扩展类（当前索引 " + indexed.size() + " 条）");
            }
            String extensionClass = indexed.get(0);
            if (!JAVA_NAME.matcher(extensionClass).matches()) {
                reject("EXTENSIONS_INDEX_INVALID", "extensions.idx 含有非法类名");
            }
            ClassInfo extension = readRequiredClass(zip, extensionClass, "EXTENSION_CLASS_MISSING",
                    "extensions.idx 指向的扩展类不在 JAR 中");
            if (!extension.hasExtensionAnnotation) {
                reject("EXTENSION_NOT_ANNOTATED", "扩展类未标注 @Extension");
            }
            if (extension.isInterface || extension.isAbstract) {
                reject("EXTENSION_NOT_PLATFORM", "扩展类必须是具体的 GameEnhancementExtension 实现");
            }
            if (!implementsInterface(zip, extension, GAME_EXTENSION_INTERFACE, new HashSet<>())) {
                reject("EXTENSION_NOT_PLATFORM", "扩展类未实现 GameEnhancementExtension");
            }

            boolean hasUi = hasUiDirectory(zip);
            if (hasUi) {
                ZipEntry index = zip.getEntry("ui/index.html");
                if (index == null || index.isDirectory()) {
                    reject("UI_INCOMPLETE", "JAR 声明了 ui/ 资源但缺少 ui/index.html");
                }
            }

            String gameCode = optionalValue(props, "plugin.gameCode");
            if (gameCode != null && !GAME_CODE.matcher(gameCode).matches()) {
                reject("GAMECODE_INVALID", "plugin.gameCode 格式无效");
            }
            String basePackage = optionalValue(props, "plugin.basePackage");
            if (basePackage != null && !JAVA_NAME.matcher(basePackage).matches()) {
                reject("BASEPACKAGE_INVALID", "plugin.basePackage 不是合法的 Java package");
            }
            String provider = optionalValue(props, "plugin.provider");
            String requires = optionalValue(props, "plugin.requires");
            String description = optionalValue(props, "plugin.description");
            List<DependencySpec> dependencies = parseDependencies(props.getProperty("plugin.dependencies"));

            long size = Files.size(jar);
            String sha256 = sha256(jar);
            return new CandidateJar(id, version, pluginClass,
                    description == null ? id : description, provider, gameCode, basePackage, hasUi,
                    requires, dependencies, sha256, size, jar);
        } catch (PluginPackageRejectedException e) {
            throw e;
        } catch (ZipException e) {
            throw new PluginPackageRejectedException("JAR_INVALID", "文件不是有效的 JAR/ZIP 或 JAR 内容损坏");
        } catch (IOException e) {
            throw new PluginStoreException("读取候选 JAR 失败，请检查服务端磁盘状态", e);
        }
    }

    public static String sha256(Path file) throws IOException {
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

    private static void validatePluginId(String id) {
        if (!PLUGIN_ID.matcher(id).matches()) {
            reject("PLUGIN_ID_INVALID", "plugin.id 只能包含字母、数字、点、下划线和连字符，且长度为 1–100");
        }
        if ("platform".equalsIgnoreCase(id)) {
            reject("PLUGIN_ID_INVALID", "plugin.id 使用了平台保留标识 platform");
        }
    }

    private static Properties requiredProperties(ZipFile zip) throws IOException {
        ZipEntry entry = zip.getEntry("plugin.properties");
        if (entry == null || entry.isDirectory()) {
            reject("DESCRIPTOR_MISSING", "平台插件 JAR 根目录必须包含 plugin.properties");
        }
        byte[] bytes = readLimited(zip, entry, MAX_DESCRIPTOR_BYTES, "DESCRIPTOR_INVALID",
                "plugin.properties 超过 64 KiB");
        Properties props = new Properties();
        try (InputStreamReader reader = new InputStreamReader(new java.io.ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (IllegalArgumentException e) {
            reject("DESCRIPTOR_INVALID", "plugin.properties 编码或转义格式无效");
        }
        return props;
    }

    private static String requiredValue(Properties props, String key, String code, String message) {
        String value = optionalValue(props, key);
        if (value == null) {
            reject(code, message);
        }
        return value;
    }

    private static String optionalValue(Properties props, String key) {
        String value = props.getProperty(key);
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static ClassInfo readRequiredClass(ZipFile zip, String binaryName, String code, String message) throws IOException {
        String entryName = binaryName.replace('.', '/') + ".class";
        ZipEntry entry = zip.getEntry(entryName);
        if (entry == null || entry.isDirectory()) {
            reject(code, message);
        }
        byte[] bytes = readLimited(zip, entry, MAX_CLASS_BYTES, "JAR_INVALID", "JAR 内类文件超过解析上限");
        try {
            ClassReader reader = new ClassReader(bytes);
            ClassInfo info = new ClassInfo();
            reader.accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public void visit(int version, int access, String name, String signature, String superName,
                                  String[] interfaces) {
                    info.name = name;
                    info.superName = superName;
                    info.access = access;
                    info.interfaces = interfaces == null ? new String[0] : interfaces;
                    info.isInterface = (access & Opcodes.ACC_INTERFACE) != 0;
                    info.isAbstract = (access & Opcodes.ACC_ABSTRACT) != 0;
                }

                @Override
                public org.springframework.asm.AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                    if (EXTENSION_ANNOTATION.equals(descriptor)) {
                        info.hasExtensionAnnotation = true;
                    }
                    return null;
                }

                @Override
                public org.springframework.asm.MethodVisitor visitMethod(int access, String name, String descriptor,
                                                                        String signature, String[] exceptions) {
                    if ("<init>".equals(name) && PLUGIN_WRAPPER_CTOR.equals(descriptor)
                            && (access & Opcodes.ACC_PRIVATE) == 0) {
                        info.constructors.add(descriptor);
                    }
                    return null;
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return info;
        } catch (RuntimeException e) {
            reject("JAR_INVALID", "JAR 内类文件格式损坏: " + binaryName);
            return null;
        }
    }

    private static ClassInfo readOptionalClass(ZipFile zip, String internalName) throws IOException {
        if (!internalName.matches("^[A-Za-z0-9_$/]+$")) {
            return null;
        }
        ZipEntry entry = zip.getEntry(internalName + ".class");
        if (entry == null || entry.isDirectory()) {
            return null;
        }
        if (entry.getSize() > MAX_CLASS_BYTES) {
            return null;
        }
        try {
            return readRequiredClass(zip, internalName.replace('/', '.'), "JAR_INVALID", "类文件无效");
        } catch (PluginPackageRejectedException e) {
            return null;
        }
    }

    private static boolean extendsPlugin(ZipFile zip, ClassInfo start, Set<String> visited) throws IOException {
        ClassInfo current = start;
        while (current != null && visited.add(current.name)) {
            String superName = current.superName;
            if (superName == null) {
                return false;
            }
            if (PLUGIN_CLASS.equals(superName)) {
                return true;
            }
            current = readOptionalClass(zip, superName);
        }
        return false;
    }

    private static boolean implementsInterface(ZipFile zip, ClassInfo start, String target,
                                               Set<String> visited) throws IOException {
        if (start == null || !visited.add(start.name)) {
            return false;
        }
        for (String iface : start.interfaces) {
            if (target.equals(iface)) {
                return true;
            }
            ClassInfo parent = readOptionalClass(zip, iface);
            if (parent != null && implementsInterface(zip, parent, target, visited)) {
                return true;
            }
        }
        String superName = start.superName;
        if (superName != null && !PLUGIN_CLASS.equals(superName)) {
            ClassInfo parent = readOptionalClass(zip, superName);
            return parent != null && implementsInterface(zip, parent, target, visited);
        }
        return false;
    }

    private static List<String> readExtensionIndex(ZipFile zip) throws IOException {
        ZipEntry entry = zip.getEntry("META-INF/extensions.idx");
        if (entry == null || entry.isDirectory()) {
            reject("EXTENSIONS_INDEX_MISSING", "平台插件必须包含 PF4J 扩展索引 META-INF/extensions.idx");
        }
        byte[] bytes = readLimited(zip, entry, MAX_EXTENSIONS_INDEX_BYTES, "EXTENSIONS_INDEX_INVALID",
                "extensions.idx 超过 256 KiB");
        List<String> classes = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new StringReader(new String(bytes, StandardCharsets.UTF_8)))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                classes.add(trimmed);
            }
        }
        if (classes.isEmpty()) {
            reject("EXTENSION_COUNT", "平台插件必须恰好声明一个 GameEnhancementExtension 扩展类（当前索引 0 条）");
        }
        return classes;
    }

    private static boolean hasUiDirectory(ZipFile zip) {
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (entry.getName().startsWith("ui/")) {
                return true;
            }
        }
        return false;
    }

    private List<DependencySpec> parseDependencies(String raw) {
        if (raw == null || raw.isBlank()) {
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
                if (dependency.getPluginId() == null || dependency.getPluginId().isBlank()) {
                    reject("DEPENDENCY_INVALID", "plugin.dependencies 依赖声明无效: " + item);
                }
                result.add(new DependencySpec(dependency.getPluginId(), dependency.getPluginVersionSupport(),
                        dependency.isOptional()));
            } catch (RuntimeException e) {
                reject("DEPENDENCY_INVALID", "plugin.dependencies 依赖声明无效: " + item);
            }
        }
        return List.copyOf(result);
    }

    private static byte[] readLimited(ZipFile zip, ZipEntry entry, int max, String code, String message) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            byte[] data = in.readNBytes(max + 1);
            if (data.length > max) {
                reject(code, message);
            }
            return data;
        }
    }

    private static void reject(String code, String message) {
        throw new PluginPackageRejectedException(code, message);
    }

    private static final class ClassInfo {
        String name;
        String superName;
        int access;
        String[] interfaces = new String[0];
        boolean hasExtensionAnnotation;
        final Set<String> constructors = new HashSet<>();
        boolean isAbstract;
        boolean isInterface;
    }
}
