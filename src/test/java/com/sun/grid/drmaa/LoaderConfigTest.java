/*
 * Copyright 2026 The drmaa-slurm-java authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.sun.grid.drmaa;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class LoaderConfigTest {
    private static final String NATIVE_DIR = System.getProperty("drmaa.test.native.dir");
    private static final String STUB_LIBRARY =
            System.getProperty("drmaa.test.stub.library");
    private static final String JNI_LIBRARY =
            System.getProperty("drmaa.test.jni.library");
    private static final String PLUGIN_LIBRARY =
            System.getProperty("drmaa.test.plugin.library");

    private static final class ProcessResult {
        final int exitCode;
        final String output;

        ProcessResult(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }
    }

    private ProcessResult runProbe(List<String> jvmProperties,
                                   Map<String, String> environment) throws Exception {
        assertNotNull(NATIVE_DIR, "drmaa.test.native.dir was not set by the build");
        assertNotNull(STUB_LIBRARY, "drmaa.test.stub.library was not set by the build");
        assertNotNull(JNI_LIBRARY, "drmaa.test.jni.library was not set by the build");

        String java = System.getProperty("java.home") + File.separator + "bin"
                + File.separator + "java";
        List<String> command = new ArrayList<String>();
        command.add(java);
        for (String property : jvmProperties) {
            command.add("-D" + property);
        }
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(LoaderProbe.class.getName());

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(true);
        Map<String, String> env = builder.environment();
        env.remove("DRMAA_LIBRARY_PATH");
        env.remove("DRMAA_JNI_LIBRARY");
        if (environment != null) {
            env.putAll(environment);
        }

        Process process = builder.start();
        StringBuilder output = new StringBuilder();
        BufferedReader reader = new BufferedReader(new InputStreamReader(
                process.getInputStream(), StandardCharsets.UTF_8));
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                output.append(line).append('\n');
            }
        } finally {
            reader.close();
        }
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IOException("LoaderProbe process timed out");
        }
        return new ProcessResult(process.exitValue(), output.toString());
    }

    private void assertStubSession(ProcessResult result) {
        assertEquals(0, result.exitCode, "child output:\n" + result.output);
        assertTrue(result.output.contains("SESSION_CLASS=com.sun.grid.drmaa.SessionImpl"),
                result.output);
        assertTrue(result.output.contains("CONTACT=session=stub-"), result.output);
        assertTrue(result.output.contains("DRM=STUB SLURM 0.0"), result.output);
        assertTrue(result.output.contains("IMPL=DRMAA for Slurm (stub) 1.0"),
                result.output);
        assertTrue(result.output.contains("VERSION=1.0"), result.output);
        // The stub identifies itself as DRMAA for Slurm, so the block_email
        // workaround sends "0" on the wire and withholds the address vector.
        assertTrue(result.output.contains("BLOCK_EMAIL_WIRE=0"), result.output);
        assertTrue(result.output.contains("EMAIL_WIRE=null"), result.output);
    }

    @Test
    void loadsBackendFromColonSeparatedPropertyList() throws Exception {
        // A directory is searched for the standard libdrmaa file names.
        Path directory = Files.createTempDirectory("drmaa-loader-test");
        String libraryName = STUB_LIBRARY.endsWith(".dylib")
                ? "libdrmaa.dylib" : "libdrmaa.so";
        Path installed = directory.resolve(libraryName);
        try {
            Files.copy(Paths.get(STUB_LIBRARY), installed);
            List<String> properties = new ArrayList<String>();
            properties.add("java.library.path=" + NATIVE_DIR);
            properties.add("drmaa.library=/nonexistent/libdrmaa.so:"
                    + directory.toAbsolutePath()
                    + ":/another/missing/libdrmaa.dylib");
            ProcessResult result = runProbe(properties, null);
            assertStubSession(result);
        } finally {
            Files.deleteIfExists(installed);
            Files.deleteIfExists(directory);
        }
    }

    @Test
    void loadsBackendFromEnvironmentVariable() throws Exception {
        List<String> properties = new ArrayList<String>();
        properties.add("java.library.path=" + NATIVE_DIR);
        ProcessResult result = runProbe(properties,
                java.util.Collections.singletonMap("DRMAA_LIBRARY_PATH",
                        "/nonexistent/libdrmaa.so:" + STUB_LIBRARY));
        assertStubSession(result);
    }

    @Test
    void loadsJniBridgeFromExplicitProperty() throws Exception {
        List<String> properties = new ArrayList<String>();
        properties.add("java.library.path=/nonexistent/java/library/path");
        properties.add("drmaa.library=" + STUB_LIBRARY);
        properties.add("drmaa.jni.library=" + JNI_LIBRARY);
        ProcessResult result = runProbe(properties, null);
        assertStubSession(result);
    }

    @Test
    void backendIsOpenedWithGlobalSymbolsForSchedulerPlugins() throws Exception {
        assertNotNull(PLUGIN_LIBRARY, "drmaa.test.plugin.library was not set by the build");
        List<String> properties = new ArrayList<String>();
        properties.add("java.library.path=" + NATIVE_DIR);
        properties.add("drmaa.library=" + STUB_LIBRARY);
        // The stub loads this plugin during init.  The plugin has an
        // unresolved reference to a stub symbol, as Slurm plugins have
        // references to libslurmfull.so symbols.  It only loads when the
        // backend was opened with RTLD_GLOBAL.
        ProcessResult result = runProbe(properties,
                java.util.Collections.singletonMap("DRMAA_STUB_TEST_PLUGIN",
                        Paths.get(PLUGIN_LIBRARY).toAbsolutePath().toString()));
        assertStubSession(result);
    }

    @Test
    void blockEmailWorkaroundCanBeDisabled() throws Exception {
        List<String> properties = new ArrayList<String>();
        properties.add("java.library.path=" + NATIVE_DIR);
        properties.add("drmaa.library=" + STUB_LIBRARY);
        properties.add("drmaa.block_email.workaround=false");
        ProcessResult result = runProbe(properties, null);
        assertEquals(0, result.exitCode, "child output:\n" + result.output);
        assertTrue(result.output.contains("BLOCK_EMAIL_WIRE=1"), result.output);
        assertTrue(result.output.contains("EMAIL_WIRE=probe@example.com"), result.output);
    }

    @Test
    void reportsHelpfulErrorForMissingBackendLibrary() throws Exception {
        List<String> properties = new ArrayList<String>();
        properties.add("java.library.path=" + NATIVE_DIR);
        properties.add("drmaa.library=/definitely/missing/libdrmaa.so");
        ProcessResult result = runProbe(properties, null);
        assertNotEquals(0, result.exitCode, result.output);
        assertTrue(result.output.contains("UnsatisfiedLinkError"), result.output);
        assertTrue(result.output.contains("Could not load the DRMAA C library"),
                result.output);
        assertTrue(result.output.contains("Configured path: /definitely/missing/libdrmaa.so"),
                result.output);
        assertTrue(result.output.contains("Tried:"), result.output);
        assertTrue(result.output.contains("DRMAA_LIBRARY_PATH"), result.output);
    }

    @Test
    void reportsHelpfulErrorForMissingJniLibrary() throws Exception {
        List<String> properties = new ArrayList<String>();
        properties.add("java.library.path=/definitely/missing/java/library/path");
        properties.add("drmaa.jni.library=/definitely/missing/libdrmaa_jni.so");
        ProcessResult result = runProbe(properties, null);
        assertNotEquals(0, result.exitCode, result.output);
        assertTrue(result.output.contains("UnsatisfiedLinkError"), result.output);
        assertTrue(result.output.contains("Cannot load the DRMAA JNI bridge library"),
                result.output);
        assertTrue(result.output.contains("drmaa.jni.library"), result.output);
        assertTrue(result.output.contains("DRMAA_JNI_LIBRARY"), result.output);
    }
}
