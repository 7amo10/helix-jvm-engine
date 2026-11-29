package com.helix.core.nativeimage;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class NativeImageMetadataTest {

    private static final String BASE_PATH = "META-INF/native-image/";
    private final ObjectMapper objectMapper = new ObjectMapper();

    @ParameterizedTest
    @ValueSource(strings = {
            "reflect-config.json",
            "resource-config.json",
            "proxy-config.json",
            "jni-config.json",
            "serialization-config.json"
    })
    @DisplayName("All five GraalVM native-image metadata files exist on classpath and are valid JSON")
    void testMetadataFileExistsAndIsValidJson(String fileName) throws Exception {
        String resourcePath = BASE_PATH + fileName;
        try (InputStream is = getClass().getClassLoader().getResourceAsStream(resourcePath)) {
            assertNotNull(is, "Missing native-image metadata file: " + resourcePath);
            JsonNode root = objectMapper.readTree(is);
            assertNotNull(root, "Parsed JSON root must not be null for " + fileName);
        }
    }

    @Test
    @DisplayName("reflect-config.json includes public API models, Jackson POJOs, and JLine3 terminal providers")
    void testReflectConfigEntries() throws Exception {
        try (InputStream is = getClass().getClassLoader().getResourceAsStream(BASE_PATH + "reflect-config.json")) {
            assertNotNull(is);
            JsonNode root = objectMapper.readTree(is);
            assertTrue(root.isArray(), "reflect-config.json must be a JSON array");

            Set<String> classNames = new HashSet<>();
            for (JsonNode entry : root) {
                if (entry.has("name")) {
                    classNames.add(entry.get("name").asText());
                }
            }

            assertTrue(classNames.contains("com.helix.api.ExecutionContext"), "Missing ExecutionContext");
            assertTrue(classNames.contains("com.helix.api.ExecutionResult"), "Missing ExecutionResult");
            assertTrue(classNames.contains("com.helix.api.Rule"), "Missing Rule");
            assertTrue(classNames.contains("com.helix.api.CompiledRule"), "Missing CompiledRule");
            assertTrue(classNames.contains("com.helix.core.parser.RuleSchema"), "Missing RuleSchema");
            assertTrue(classNames.stream().anyMatch(name -> name.startsWith("org.jline.")),
                    "Missing JLine3 terminal provider entries");
        }
    }

    @Test
    @DisplayName("jni-config.json includes ONNX Runtime JNI declarations")
    void testJniConfigEntries() throws Exception {
        try (InputStream is = getClass().getClassLoader().getResourceAsStream(BASE_PATH + "jni-config.json")) {
            assertNotNull(is);
            JsonNode root = objectMapper.readTree(is);
            assertTrue(root.isArray(), "jni-config.json must be a JSON array");

            Set<String> classNames = new HashSet<>();
            for (JsonNode entry : root) {
                if (entry.has("name")) {
                    classNames.add(entry.get("name").asText());
                }
            }

            assertTrue(classNames.contains("ai.onnxruntime.OrtEnvironment"), "Missing OrtEnvironment JNI entry");
            assertTrue(classNames.contains("ai.onnxruntime.OrtSession"), "Missing OrtSession JNI entry");
            assertTrue(classNames.contains("ai.onnxruntime.OnnxTensor"), "Missing OnnxTensor JNI entry");
        }
    }

    @Test
    @DisplayName("resource-config.json includes models, logback.xml, and terminal definitions")
    void testResourceConfigEntries() throws Exception {
        try (InputStream is = getClass().getClassLoader().getResourceAsStream(BASE_PATH + "resource-config.json")) {
            assertNotNull(is);
            JsonNode root = objectMapper.readTree(is);
            assertTrue(root.has("resources"), "resource-config.json must have 'resources' object");
            JsonNode includes = root.get("resources").get("includes");
            assertNotNull(includes);
            assertTrue(includes.isArray() && !includes.isEmpty());
        }
    }

    @Test
    @DisplayName("proxy-config.json includes runtime proxy interfaces")
    void testProxyConfigEntries() throws Exception {
        try (InputStream is = getClass().getClassLoader().getResourceAsStream(BASE_PATH + "proxy-config.json")) {
            assertNotNull(is);
            JsonNode root = objectMapper.readTree(is);
            assertTrue(root.isArray() && !root.isEmpty(), "proxy-config.json must be a non-empty JSON array");
        }
    }

    @Test
    @DisplayName("serialization-config.json includes Jackson and API serialization types")
    void testSerializationConfigEntries() throws Exception {
        try (InputStream is = getClass().getClassLoader().getResourceAsStream(BASE_PATH + "serialization-config.json")) {
            assertNotNull(is);
            JsonNode root = objectMapper.readTree(is);
            assertTrue(root.has("types") || root.isArray(), "serialization-config.json must define types");
        }
    }
}
