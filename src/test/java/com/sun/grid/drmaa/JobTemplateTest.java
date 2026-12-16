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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.ggf.drmaa.FileTransferMode;
import org.ggf.drmaa.InternalException;
import org.ggf.drmaa.InvalidAttributeFormatException;
import org.ggf.drmaa.InvalidAttributeValueException;
import org.ggf.drmaa.InvalidJobTemplateException;
import org.ggf.drmaa.JobTemplate;
import org.ggf.drmaa.PartialTimestamp;
import org.ggf.drmaa.SimpleJobTemplate;
import org.ggf.drmaa.UnsupportedAttributeException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class JobTemplateTest extends SessionTestBase {
    private JobTemplate jt;

    @BeforeEach
    void createTemplate() throws Exception {
        startSession();
        jt = session.createJobTemplate();
    }

    @Test
    void unsetAttributesUseStableJavaDefaults() throws Exception {
        assertNull(jt.getRemoteCommand());
        assertNull(jt.getArgs());
        assertEquals(JobTemplate.ACTIVE_STATE, jt.getJobSubmissionState());
        assertNull(jt.getJobEnvironment());
        assertNull(jt.getWorkingDirectory());
        assertNull(jt.getJobCategory());
        assertNull(jt.getNativeSpecification());
        assertNull(jt.getEmail());
        assertFalse(jt.getBlockEmail());
        assertNull(jt.getStartTime());
        assertNull(jt.getJobName());
        assertNull(jt.getInputPath());
        assertNull(jt.getOutputPath());
        assertNull(jt.getErrorPath());
        assertFalse(jt.getJoinFiles());
        assertEquals(0L, jt.getHardWallclockTimeLimit());
    }

    @Test
    void scalarAttributesRoundTrip() throws Exception {
        jt.setRemoteCommand("/bin/echo");
        assertEquals("/bin/echo", jt.getRemoteCommand());

        jt.setWorkingDirectory("/tmp/work");
        assertEquals("/tmp/work", jt.getWorkingDirectory());

        jt.setJobCategory("normal");
        assertEquals("normal", jt.getJobCategory());

        jt.setNativeSpecification("-n 2 --comment=test");
        assertEquals("-n 2 --comment=test", jt.getNativeSpecification());

        jt.setJobName("my_job");
        assertEquals("my_job", jt.getJobName());

        jt.setInputPath(":/tmp/in");
        assertEquals(":/tmp/in", jt.getInputPath());
        jt.setOutputPath(":/tmp/out");
        assertEquals(":/tmp/out", jt.getOutputPath());
        jt.setErrorPath(":/tmp/err");
        assertEquals(":/tmp/err", jt.getErrorPath());

        jt.setBlockEmail(true);
        assertTrue(jt.getBlockEmail());
        jt.setBlockEmail(false);
        assertFalse(jt.getBlockEmail());

        jt.setJoinFiles(true);
        assertTrue(jt.getJoinFiles());
        jt.setJoinFiles(false);
        assertFalse(jt.getJoinFiles());

        jt.setJobSubmissionState(JobTemplate.HOLD_STATE);
        assertEquals(JobTemplate.HOLD_STATE, jt.getJobSubmissionState());
        jt.setJobSubmissionState(JobTemplate.ACTIVE_STATE);
        assertEquals(JobTemplate.ACTIVE_STATE, jt.getJobSubmissionState());

        PartialTimestamp start = new PartialTimestamp(2027, 0, 15, 10, 30, 45);
        jt.setStartTime(start);
        PartialTimestamp returned = jt.getStartTime();
        assertNotNull(returned);
        assertEquals(start.getTime(), returned.getTime());
        jt.setStartTime(null);
        assertNull(jt.getStartTime());

        jt.setHardWallclockTimeLimit(3661L);
        assertEquals(3661L, jt.getHardWallclockTimeLimit());
        jt.setHardWallclockTimeLimit(0L);
        assertEquals(0L, jt.getHardWallclockTimeLimit());
    }

    @Test
    void scalarAttributesCanBeClearedWithNull() throws Exception {
        jt.setRemoteCommand("/bin/echo");
        jt.setRemoteCommand(null);
        assertNull(jt.getRemoteCommand());

        jt.setWorkingDirectory("/tmp");
        jt.setWorkingDirectory(null);
        assertNull(jt.getWorkingDirectory());

        jt.setNativeSpecification("-N 1");
        jt.setNativeSpecification(null);
        assertNull(jt.getNativeSpecification());
    }

    @Test
    void vectorAttributesRoundTripAndReturnCopies() throws Exception {
        List<String> args = Arrays.asList("alpha", "beta gamma", "");
        jt.setArgs(args);
        assertEquals(args, jt.getArgs());
        List returnedArgs = jt.getArgs();
        returnedArgs.add("mutated");
        assertEquals(args, jt.getArgs());

        jt.setArgs(Collections.emptyList());
        assertEquals(Collections.emptyList(), jt.getArgs());
        jt.setArgs(null);
        assertNull(jt.getArgs());

        Map<String, String> env = new LinkedHashMap<String, String>();
        env.put("ALPHA", "1");
        env.put("BETA", "x=y");
        jt.setJobEnvironment(env);
        assertEquals(env, jt.getJobEnvironment());
        Map returnedEnv = jt.getJobEnvironment();
        returnedEnv.put("MUTATED", "yes");
        assertEquals(env, jt.getJobEnvironment());
        jt.setJobEnvironment(Collections.<String, String>emptyMap());
        assertEquals(Collections.emptyMap(), jt.getJobEnvironment());
        jt.setJobEnvironment(null);
        assertNull(jt.getJobEnvironment());

        Set<String> email = new HashSet<String>(Arrays.asList("a@example.org", "b@example.org"));
        jt.setEmail(email);
        assertEquals(email, jt.getEmail());
        Set returnedEmail = jt.getEmail();
        returnedEmail.add("mutated@example.org");
        assertEquals(email, jt.getEmail());
        jt.setEmail(Collections.<String>emptySet());
        assertEquals(Collections.emptySet(), jt.getEmail());
        jt.setEmail(null);
        assertNull(jt.getEmail());
    }

    @Test
    void timeLimitConversionUsesDrmmaFormat() {
        assertEquals("0:0:0", JobTemplateImpl.formatTimeLimit(0L));
        assertEquals("0:0:59", JobTemplateImpl.formatTimeLimit(59L));
        assertEquals("0:1:0", JobTemplateImpl.formatTimeLimit(60L));
        assertEquals("1:1:1", JobTemplateImpl.formatTimeLimit(3661L));
        assertEquals("0:0:1", JobTemplateImpl.formatTimeLimit(1L));

        assertEquals(0L, JobTemplateImpl.parseTimeLimit("0"));
        assertEquals(5L, JobTemplateImpl.parseTimeLimit("5"));
        assertEquals(123L, JobTemplateImpl.parseTimeLimit("2:03"));
        assertEquals(3661L, JobTemplateImpl.parseTimeLimit("1:1:1"));
        assertEquals(3661L, JobTemplateImpl.parseTimeLimit("3661"));

        assertThrows(InternalException.class, () -> JobTemplateImpl.parseTimeLimit("1::2"));
        assertThrows(InternalException.class, () -> JobTemplateImpl.parseTimeLimit("abc"));
        assertThrows(InternalException.class, () -> JobTemplateImpl.parseTimeLimit("1:2:3:4"));
        assertThrows(InternalException.class, () -> JobTemplateImpl.parseTimeLimit("-1"));
    }

    @Test
    void optionalAttributesReportUnsupportedByBackend() throws Exception {
        assertThrows(UnsupportedAttributeException.class,
                () -> jt.setTransferFiles(new FileTransferMode(true, false, true)));
        assertThrows(UnsupportedAttributeException.class, () -> jt.setTransferFiles(null));
        assertThrows(UnsupportedAttributeException.class, () -> jt.getTransferFiles());

        PartialTimestamp deadline = new PartialTimestamp(2027, 0, 15, 10, 30, 45);
        assertThrows(UnsupportedAttributeException.class, () -> jt.setDeadlineTime(deadline));
        assertThrows(UnsupportedAttributeException.class, () -> jt.setDeadlineTime(null));
        assertThrows(UnsupportedAttributeException.class, () -> jt.getDeadlineTime());

        assertThrows(UnsupportedAttributeException.class,
                () -> jt.setSoftWallclockTimeLimit(60L));
        assertThrows(UnsupportedAttributeException.class,
                () -> jt.getSoftWallclockTimeLimit());
        assertThrows(UnsupportedAttributeException.class,
                () -> jt.setHardRunDurationLimit(60L));
        assertThrows(UnsupportedAttributeException.class,
                () -> jt.getHardRunDurationLimit());
        assertThrows(UnsupportedAttributeException.class,
                () -> jt.setSoftRunDurationLimit(60L));
        assertThrows(UnsupportedAttributeException.class,
                () -> jt.getSoftRunDurationLimit());
    }

    @Test
    void invalidValuesAreRejectedAndDoNotChangeTemplate() throws Exception {
        assertThrows(InvalidAttributeValueException.class,
                () -> jt.setJobSubmissionState(42));

        assertThrows(IllegalArgumentException.class,
                () -> jt.setInputPath("/tmp/" + JobTemplate.HOME_DIRECTORY));
        assertThrows(IllegalArgumentException.class,
                () -> jt.setOutputPath("/tmp/" + JobTemplate.WORKING_DIRECTORY));
        assertThrows(IllegalArgumentException.class,
                () -> jt.setErrorPath("/tmp/" + JobTemplate.HOME_DIRECTORY));

        jt.setJobName("valid_name");
        assertThrows(InvalidAttributeValueException.class, () -> jt.setJobName("bad name"));
        assertEquals("valid_name", jt.getJobName());

        assertThrows(IllegalArgumentException.class,
                () -> jt.setHardWallclockTimeLimit(-1L));

        assertThrows(IllegalArgumentException.class,
                () -> jt.setArgs(Arrays.asList("ok", null)));
        assertThrows(IllegalArgumentException.class,
                () -> jt.setEmail(new HashSet<String>(Arrays.asList("a@b", null))));
        Map<String, String> envWithNull = new HashMap<String, String>();
        envWithNull.put("KEY", null);
        assertThrows(IllegalArgumentException.class, () -> jt.setJobEnvironment(envWithNull));
        assertNull(jt.getJobEnvironment());
    }

    @Test
    void attributeNamesListTheAttributesSupportedByTheBackend() throws Exception {
        Set names = jt.getAttributeNames();
        assertEquals(16, names.size());
        assertTrue(names.containsAll(Arrays.asList(
                "drmaa_remote_command",
                "drmaa_js_state",
                "drmaa_wd",
                "drmaa_job_category",
                "drmaa_native_specification",
                "drmaa_block_email",
                "drmaa_start_time",
                "drmaa_job_name",
                "drmaa_input_path",
                "drmaa_output_path",
                "drmaa_error_path",
                "drmaa_join_files",
                "drmaa_wct_hlimit",
                "drmaa_v_argv",
                "drmaa_v_env",
                "drmaa_v_email")));
        assertFalse(names.contains("drmaa_deadline_time"));
        assertFalse(names.contains("drmaa_transfer_files"));
        assertFalse(names.contains("drmaa_wct_slimit"));
        assertFalse(names.contains("drmaa_duration_hlimit"));
        assertFalse(names.contains("drmaa_duration_slimit"));
    }

    @Test
    void deletedTemplateRejectsAllOperations() throws Exception {
        jt.setRemoteCommand("/bin/true");
        session.deleteJobTemplate(jt);

        assertThrows(InvalidJobTemplateException.class, () -> jt.getRemoteCommand());
        assertThrows(InvalidJobTemplateException.class,
                () -> jt.setRemoteCommand("/bin/false"));
        assertThrows(InvalidJobTemplateException.class, () -> jt.getArgs());
        assertThrows(InvalidJobTemplateException.class, () -> jt.setArgs(Arrays.asList("x")));
        assertThrows(InvalidJobTemplateException.class, () -> jt.getAttributeNames());
        assertThrows(InvalidJobTemplateException.class, () -> session.deleteJobTemplate(jt));
        assertThrows(InvalidJobTemplateException.class, () -> session.runJob(jt));
        assertThrows(InvalidJobTemplateException.class,
                () -> session.runBulkJobs(jt, 1, 2, 1));
    }

    @Test
    void foreignTemplateIsRejected() throws Exception {
        SimpleJobTemplate foreign = new SimpleJobTemplate();
        assertThrows(InvalidJobTemplateException.class,
                () -> session.deleteJobTemplate(foreign));
        assertThrows(InvalidJobTemplateException.class, () -> session.runJob(foreign));
        assertThrows(InvalidJobTemplateException.class,
                () -> session.runBulkJobs(foreign, 1, 2, 1));
    }

    @Test
    void templateIdentityIsBasedOnNativeHandle() throws Exception {
        JobTemplate other = session.createJobTemplate();
        assertTrue(jt.equals(jt));
        assertFalse(jt.equals(other));
        assertFalse(other.equals(jt));
        assertNotEquals(jt.hashCode(), other.hashCode());
        assertFalse(jt.equals(null));
        assertFalse(jt.equals("not a template"));
        session.deleteJobTemplate(other);
    }

    @Test
    void templateGettersAfterSessionExitThrowInvalidJobTemplate() throws Exception {
        jt.setRemoteCommand("/bin/true");
        session.exit();
        assertThrows(InvalidJobTemplateException.class, () -> jt.getRemoteCommand());
        assertThrows(InvalidJobTemplateException.class, () -> jt.getAttributeNames());
        assertThrows(InvalidJobTemplateException.class,
                () -> session.runJob(jt));
    }

    @Test
    void listMutationDoesNotAffectStoredArgs() throws Exception {
        List<String> args = new ArrayList<String>(Arrays.asList("one", "two"));
        jt.setArgs(args);
        args.add("three");
        assertEquals(Arrays.asList("one", "two"), jt.getArgs());
    }

    @Test
    void blockEmailIsInvertedOnTheWireForSlurmDrmaaBackend() throws Exception {
        SessionImpl sessionImpl = (SessionImpl) session;
        JobTemplateImpl templateImpl = (JobTemplateImpl) jt;

        jt.setBlockEmail(true);
        assertTrue(jt.getBlockEmail());
        String[] enabledWire = sessionImpl.nativeGetAttribute(
                templateImpl.getId(), "drmaa_block_email");
        assertNotNull(enabledWire);
        assertEquals(1, enabledWire.length);
        // slurm-drmaa interprets "0" as block e-mail.
        assertEquals("0", enabledWire[0]);

        jt.setBlockEmail(false);
        assertFalse(jt.getBlockEmail());
        String[] disabledWire = sessionImpl.nativeGetAttribute(
                templateImpl.getId(), "drmaa_block_email");
        assertNotNull(disabledWire);
        assertEquals("1", disabledWire[0]);
    }

    @Test
    void blockEmailWorkaroundWithholdsEmailVectorFromSlurmDrmaa() throws Exception {
        SessionImpl sessionImpl = (SessionImpl) session;
        JobTemplateImpl templateImpl = (JobTemplateImpl) jt;
        Set<String> first = new HashSet<String>(Collections.singletonList("first@example.com"));
        Set<String> second = new HashSet<String>(Collections.singletonList("second@example.com"));

        jt.setEmail(first);
        jt.setBlockEmail(true);
        assertTrue(jt.getBlockEmail());
        assertEquals(first, jt.getEmail());
        assertEquals(0, wireEmail(sessionImpl, templateImpl).length);

        // Addresses set while blocked stay in the Java mirror only.
        jt.setEmail(second);
        assertEquals(second, jt.getEmail());
        assertEquals(0, wireEmail(sessionImpl, templateImpl).length);

        // Unblocking sends the current address vector again.
        jt.setBlockEmail(false);
        assertFalse(jt.getBlockEmail());
        assertEquals(second, jt.getEmail());
        assertArrayEquals(new String[] {"second@example.com"},
                wireEmail(sessionImpl, templateImpl));

        // Blocking first also hides addresses set afterwards.
        jt.setBlockEmail(true);
        jt.setEmail(null);
        assertNull(jt.getEmail());
        assertEquals(0, wireEmail(sessionImpl, templateImpl).length);
        Set<String> many = new HashSet<String>(Arrays.asList(
                "one@example.com", "two@example.com"));
        jt.setEmail(many);
        assertEquals(many, jt.getEmail());
        assertEquals(0, wireEmail(sessionImpl, templateImpl).length);
        jt.setBlockEmail(false);
        Set<String> restored = new HashSet<String>(Arrays.asList(
                wireEmail(sessionImpl, templateImpl)));
        assertEquals(many, restored);
        assertEquals(2, wireEmail(sessionImpl, templateImpl).length);
    }

    private static String[] wireEmail(SessionImpl sessionImpl, JobTemplateImpl templateImpl)
            throws Exception {
        String[] values = sessionImpl.nativeGetAttribute(
                templateImpl.getId(), "drmaa_v_email");
        return values == null ? new String[0] : values;
    }

    @Test
    void slurmDrmaaPathFormatIsCheckedAtSubmission() throws Exception {
        JobTemplate bad = session.createJobTemplate();
        try {
            bad.setRemoteCommand("/bin/true");
            // The setter accepts the path; slurm-drmaa rejects a missing colon
            // when the job is submitted.
            bad.setOutputPath("/tmp/no-colon");
            assertThrows(InvalidAttributeFormatException.class,
                    () -> session.runJob(bad));
        } finally {
            session.deleteJobTemplate(bad);
        }
    }
}
