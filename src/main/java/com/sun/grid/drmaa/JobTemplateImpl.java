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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.ggf.drmaa.DrmaaException;
import org.ggf.drmaa.FileTransferMode;
import org.ggf.drmaa.InternalException;
import org.ggf.drmaa.InvalidAttributeValueException;
import org.ggf.drmaa.JobTemplate;
import org.ggf.drmaa.PartialTimestamp;
import org.ggf.drmaa.PartialTimestampFormat;
import org.ggf.drmaa.UnsupportedAttributeException;

/**
 * A DRMAA job template stored in the native DRMAA C library.
 *
 * <p>The C libraries disagree on how an unset attribute is reported:
 * SGE returns {@code DRMAA_ERRNO_INVALID_ATTRIBUTE_VALUE}, while slurm-drmaa
 * returns an empty string or an empty vector.  To give Java callers one stable
 * behavior, this class keeps a mirror of the attributes that were set
 * successfully.  Native getters are still called, so an invalid template,
 * an inactive session, or an unsupported attribute is reported by the
 * backend.</p>
 */
public class JobTemplateImpl implements JobTemplate {
    private static final String REMOTE_COMMAND = "drmaa_remote_command";
    private static final String ARGV = "drmaa_v_argv";
    private static final String JS_STATE = "drmaa_js_state";
    private static final String ENVIRONMENT = "drmaa_v_env";
    private static final String WORKING_DIRECTORY_ATTR = "drmaa_wd";
    private static final String JOB_CATEGORY = "drmaa_job_category";
    private static final String NATIVE_SPECIFICATION = "drmaa_native_specification";
    private static final String EMAIL = "drmaa_v_email";
    private static final String BLOCK_EMAIL = "drmaa_block_email";
    private static final String START_TIME = "drmaa_start_time";
    private static final String JOB_NAME = "drmaa_job_name";
    private static final String INPUT_PATH = "drmaa_input_path";
    private static final String OUTPUT_PATH = "drmaa_output_path";
    private static final String ERROR_PATH = "drmaa_error_path";
    private static final String JOIN_FILES = "drmaa_join_files";
    private static final String TRANSFER_FILES = "drmaa_transfer_files";
    private static final String DEADLINE_TIME = "drmaa_deadline_time";
    private static final String HARD_WALLCLOCK_LIMIT = "drmaa_wct_hlimit";
    private static final String SOFT_WALLCLOCK_LIMIT = "drmaa_wct_slimit";
    private static final String HARD_RUN_DURATION_LIMIT = "drmaa_duration_hlimit";
    private static final String SOFT_RUN_DURATION_LIMIT = "drmaa_duration_slimit";

    private static final String HOLD = "drmaa_hold";
    private static final String ACTIVE = "drmaa_active";
    private static final String TRUE = "1";
    private static final String FALSE = "0";
    private static final String JOIN_YES = "y";
    private static final String JOIN_NO = "n";

    private final SessionImpl session;
    private final int id;
    private final Map<String, String> scalarValues = new HashMap<String, String>();
    private final Map<String, List<String>> vectorValues =
            new HashMap<String, List<String>>();

    JobTemplateImpl(SessionImpl session, int id) {
        this.session = session;
        this.id = id;
    }

    SessionImpl getSession() {
        return session;
    }

    int getId() {
        return id;
    }

    // ------------------------------------------------------------------
    // Scalar string attributes
    // ------------------------------------------------------------------

    @Override
    public synchronized void setRemoteCommand(String remoteCommand) throws DrmaaException {
        setScalar(REMOTE_COMMAND, remoteCommand);
    }

    @Override
    public synchronized String getRemoteCommand() throws DrmaaException {
        return getScalar(REMOTE_COMMAND);
    }

    @Override
    public synchronized void setWorkingDirectory(String wd) throws DrmaaException {
        setScalar(WORKING_DIRECTORY_ATTR, wd);
    }

    @Override
    public synchronized String getWorkingDirectory() throws DrmaaException {
        return getScalar(WORKING_DIRECTORY_ATTR);
    }

    @Override
    public synchronized void setJobCategory(String category) throws DrmaaException {
        setScalar(JOB_CATEGORY, category);
    }

    @Override
    public synchronized String getJobCategory() throws DrmaaException {
        return getScalar(JOB_CATEGORY);
    }

    @Override
    public synchronized void setNativeSpecification(String spec) throws DrmaaException {
        setScalar(NATIVE_SPECIFICATION, spec);
    }

    @Override
    public synchronized String getNativeSpecification() throws DrmaaException {
        return getScalar(NATIVE_SPECIFICATION);
    }

    @Override
    public synchronized void setJobName(String name) throws DrmaaException {
        setScalar(JOB_NAME, name);
    }

    @Override
    public synchronized String getJobName() throws DrmaaException {
        return getScalar(JOB_NAME);
    }

    @Override
    public synchronized void setInputPath(String inputPath) throws DrmaaException {
        checkPath(inputPath);
        setScalar(INPUT_PATH, inputPath);
    }

    @Override
    public synchronized String getInputPath() throws DrmaaException {
        return getScalar(INPUT_PATH);
    }

    @Override
    public synchronized void setOutputPath(String outputPath) throws DrmaaException {
        checkPath(outputPath);
        setScalar(OUTPUT_PATH, outputPath);
    }

    @Override
    public synchronized String getOutputPath() throws DrmaaException {
        return getScalar(OUTPUT_PATH);
    }

    @Override
    public synchronized void setErrorPath(String errorPath) throws DrmaaException {
        checkPath(errorPath);
        setScalar(ERROR_PATH, errorPath);
    }

    @Override
    public synchronized String getErrorPath() throws DrmaaException {
        return getScalar(ERROR_PATH);
    }

    // ------------------------------------------------------------------
    // Vector attributes
    // ------------------------------------------------------------------

    @Override
    public synchronized void setArgs(List args) throws DrmaaException {
        if (args == null) {
            setVector(ARGV, null);
            return;
        }
        List<String> values = new ArrayList<String>(args.size());
        for (Object arg : args) {
            if (arg == null) {
                throw new IllegalArgumentException("Job argument is null");
            }
            values.add(String.valueOf(arg));
        }
        setVector(ARGV, values.toArray(new String[values.size()]));
    }

    @Override
    public synchronized List getArgs() throws DrmaaException {
        List<String> values = getVector(ARGV);
        return values == null ? null : new ArrayList<String>(values);
    }

    @Override
    public synchronized void setJobEnvironment(Map env) throws DrmaaException {
        if (env == null) {
            setVector(ENVIRONMENT, null);
            return;
        }
        List<String> entries = new ArrayList<String>(env.size());
        for (Object item : env.entrySet()) {
            Map.Entry entry = (Map.Entry) item;
            if (entry.getKey() == null || entry.getValue() == null) {
                throw new IllegalArgumentException(
                        "Job environment keys and values must not be null");
            }
            entries.add(String.valueOf(entry.getKey()) + "=" + String.valueOf(entry.getValue()));
        }
        setVector(ENVIRONMENT, entries.toArray(new String[entries.size()]));
    }

    @Override
    public synchronized Map getJobEnvironment() throws DrmaaException {
        List<String> entries = getVector(ENVIRONMENT);
        if (entries == null) {
            return null;
        }
        Map<String, String> env = new HashMap<String, String>();
        for (String entry : entries) {
            int equals = entry.indexOf('=');
            if (equals < 0) {
                env.put(entry, "");
            } else {
                env.put(entry.substring(0, equals), entry.substring(equals + 1));
            }
        }
        return env;
    }

    @Override
    public synchronized void setEmail(Set email) throws DrmaaException {
        if (email == null) {
            setVector(EMAIL, null);
            return;
        }
        List<String> values = new ArrayList<String>(email.size());
        for (Object address : email) {
            if (address == null) {
                throw new IllegalArgumentException("E-mail address is null");
            }
            values.add(String.valueOf(address));
        }
        setEmailValues(values.toArray(new String[values.size()]));
    }

    /**
     * slurm-drmaa sets mail_type whenever an address is in drmaa_v_email,
     * and its block-email path only removes mail_user.  Slurm then fills a
     * missing MailUser with the submitting user, so mail is still sent.
     * While the workaround is active and e-mail is blocked, keep the
     * addresses in the Java mirror but send no vector to the backend.
     */
    private void setEmailValues(String[] values) throws DrmaaException {
        if (values != null && isEmailBlockedWithWorkaround()) {
            session.nativeSetAttributeValues(id, EMAIL, null);
            storeVectorMirror(EMAIL, values);
        } else {
            setVector(EMAIL, values);
        }
    }

    private boolean isEmailBlockedWithWorkaround() {
        return TRUE.equals(scalarValues.get(BLOCK_EMAIL))
                && session.nativeBlockEmailWorkaroundActive();
    }

    @Override
    public synchronized Set getEmail() throws DrmaaException {
        List<String> values = getVector(EMAIL);
        return values == null ? null : new HashSet<String>(values);
    }

    // ------------------------------------------------------------------
    // State and boolean attributes
    // ------------------------------------------------------------------

    @Override
    public synchronized void setJobSubmissionState(int state) throws DrmaaException {
        if (state == HOLD_STATE) {
            setScalar(JS_STATE, HOLD);
        } else if (state == ACTIVE_STATE) {
            setScalar(JS_STATE, ACTIVE);
        } else {
            throw new InvalidAttributeValueException(
                    "jobSubmissionState attribute is invalid: " + state);
        }
    }

    @Override
    public synchronized int getJobSubmissionState() throws DrmaaException {
        String value = getScalar(JS_STATE);
        if (value == null || ACTIVE.equals(value)) {
            return ACTIVE_STATE;
        }
        if (HOLD.equals(value)) {
            return HOLD_STATE;
        }
        throw new InternalException("jobSubmissionState property is unparsable: " + value);
    }

    @Override
    public synchronized void setBlockEmail(boolean blockEmail) throws DrmaaException {
        setScalar(BLOCK_EMAIL, blockEmail ? TRUE : FALSE);
        if (!session.nativeBlockEmailWorkaroundActive()) {
            return;
        }
        List<String> stored = vectorValues.get(EMAIL);
        if (stored == null || stored.isEmpty()) {
            return;
        }
        session.nativeSetAttributeValues(id, EMAIL,
                blockEmail ? null : stored.toArray(new String[stored.size()]));
    }

    @Override
    public synchronized boolean getBlockEmail() throws DrmaaException {
        String value = getScalar(BLOCK_EMAIL);
        if (value == null) {
            return false;
        }
        if (TRUE.equals(value)) {
            return true;
        }
        if (FALSE.equals(value)) {
            return false;
        }
        throw new InternalException("blockEmail property is unparsable: " + value);
    }

    @Override
    public synchronized void setJoinFiles(boolean join) throws DrmaaException {
        setScalar(JOIN_FILES, join ? JOIN_YES : JOIN_NO);
    }

    @Override
    public synchronized boolean getJoinFiles() throws DrmaaException {
        String value = getScalar(JOIN_FILES);
        return value != null && JOIN_YES.equalsIgnoreCase(value);
    }

    // ------------------------------------------------------------------
    // Time attributes
    // ------------------------------------------------------------------

    @Override
    public synchronized void setStartTime(PartialTimestamp startTime) throws DrmaaException {
        if (startTime == null) {
            setScalar(START_TIME, null);
            return;
        }
        setScalar(START_TIME, new PartialTimestampFormat().format(startTime));
    }

    @Override
    public synchronized PartialTimestamp getStartTime() throws DrmaaException {
        String value = getScalar(START_TIME);
        if (value == null) {
            return null;
        }
        try {
            return new PartialTimestampFormat().parse(value);
        } catch (java.text.ParseException e) {
            InternalException failure =
                    new InternalException("startTime property is unparsable: " + value);
            failure.initCause(e);
            throw failure;
        }
    }

    @Override
    public synchronized void setDeadlineTime(PartialTimestamp deadline)
            throws DrmaaException {
        if (deadline == null) {
            setScalar(DEADLINE_TIME, null);
            return;
        }
        setScalar(DEADLINE_TIME, new PartialTimestampFormat().format(deadline));
    }

    @Override
    public synchronized PartialTimestamp getDeadlineTime() throws DrmaaException {
        String value = getScalar(DEADLINE_TIME);
        if (value == null) {
            return null;
        }
        try {
            return new PartialTimestampFormat().parse(value);
        } catch (java.text.ParseException e) {
            InternalException failure =
                    new InternalException("deadlineTime property is unparsable: " + value);
            failure.initCause(e);
            throw failure;
        }
    }

    @Override
    public synchronized void setHardWallclockTimeLimit(long hardWallclockLimit)
            throws DrmaaException {
        setTimeLimit(HARD_WALLCLOCK_LIMIT, hardWallclockLimit);
    }

    @Override
    public synchronized long getHardWallclockTimeLimit() throws DrmaaException {
        return getTimeLimit(HARD_WALLCLOCK_LIMIT);
    }

    @Override
    public synchronized void setSoftWallclockTimeLimit(long softWallclockLimit)
            throws DrmaaException {
        setTimeLimit(SOFT_WALLCLOCK_LIMIT, softWallclockLimit);
    }

    @Override
    public synchronized long getSoftWallclockTimeLimit() throws DrmaaException {
        return getTimeLimit(SOFT_WALLCLOCK_LIMIT);
    }

    @Override
    public synchronized void setHardRunDurationLimit(long hardRunLimit)
            throws DrmaaException {
        setTimeLimit(HARD_RUN_DURATION_LIMIT, hardRunLimit);
    }

    @Override
    public synchronized long getHardRunDurationLimit() throws DrmaaException {
        return getTimeLimit(HARD_RUN_DURATION_LIMIT);
    }

    @Override
    public synchronized void setSoftRunDurationLimit(long softRunLimit)
            throws DrmaaException {
        setTimeLimit(SOFT_RUN_DURATION_LIMIT, softRunLimit);
    }

    @Override
    public synchronized long getSoftRunDurationLimit() throws DrmaaException {
        return getTimeLimit(SOFT_RUN_DURATION_LIMIT);
    }

    // ------------------------------------------------------------------
    // File transfer attributes
    // ------------------------------------------------------------------

    @Override
    public synchronized void setTransferFiles(FileTransferMode mode) throws DrmaaException {
        if (mode == null) {
            setScalar(TRANSFER_FILES, null);
            return;
        }
        StringBuilder value = new StringBuilder(3);
        if (mode.getInputStream()) {
            value.append('i');
        }
        if (mode.getOutputStream()) {
            value.append('o');
        }
        if (mode.getErrorStream()) {
            value.append('e');
        }
        setScalar(TRANSFER_FILES, value.toString());
    }

    @Override
    public synchronized FileTransferMode getTransferFiles() throws DrmaaException {
        String value = getScalar(TRANSFER_FILES);
        if (value == null) {
            return null;
        }
        return new FileTransferMode(
                value.indexOf('i') >= 0,
                value.indexOf('o') >= 0,
                value.indexOf('e') >= 0);
    }

    // ------------------------------------------------------------------
    // Introspection and identity
    // ------------------------------------------------------------------

    @Override
    public synchronized Set getAttributeNames() throws DrmaaException {
        String[] names = session.nativeGetAttributeNames(id);
        Set<String> result = new HashSet<String>();
        if (names != null) {
            result.addAll(Arrays.asList(names));
        }
        return result;
    }

    @Override
    public synchronized boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof JobTemplateImpl)) {
            return false;
        }
        JobTemplateImpl other = (JobTemplateImpl) obj;
        return session == other.session && id == other.id;
    }

    @Override
    public synchronized int hashCode() {
        return 31 * System.identityHashCode(session) + id;
    }

    // ------------------------------------------------------------------
    // Internal helpers
    // ------------------------------------------------------------------

    private void setScalar(String name, String value) throws DrmaaException {
        session.nativeSetAttributeValue(id, name, value);
        if (value == null) {
            scalarValues.remove(name);
        } else {
            scalarValues.put(name, value);
        }
    }

    private String getScalar(String name) throws DrmaaException {
        // The native getter validates the template, the session, and whether
        // the backend supports this attribute.
        session.nativeGetAttribute(id, name);
        return scalarValues.get(name);
    }

    private void setVector(String name, String[] values) throws DrmaaException {
        session.nativeSetAttributeValues(id, name, values);
        storeVectorMirror(name, values);
    }

    private void storeVectorMirror(String name, String[] values) {
        if (values == null) {
            vectorValues.remove(name);
        } else {
            vectorValues.put(name, new ArrayList<String>(Arrays.asList(values)));
        }
    }

    private List<String> getVector(String name) throws DrmaaException {
        session.nativeGetAttribute(id, name);
        List<String> values = vectorValues.get(name);
        return values == null ? null : new ArrayList<String>(values);
    }

    private void setTimeLimit(String name, long seconds) throws DrmaaException {
        if (seconds < 0) {
            throw new IllegalArgumentException("Time limit must not be negative: " + seconds);
        }
        setScalar(name, formatTimeLimit(seconds));
    }

    private long getTimeLimit(String name) throws DrmaaException {
        String value = getScalar(name);
        return value == null ? 0L : parseTimeLimit(value);
    }

    /**
     * Formats seconds as the DRMAA C {@code [[h:]m:]s} time limit string.
     * The full {@code h:m:s} form is accepted by slurm-drmaa and SGE.
     */
    static String formatTimeLimit(long seconds) {
        long hours = seconds / 3600L;
        long minutes = (seconds % 3600L) / 60L;
        long secs = seconds % 60L;
        return hours + ":" + minutes + ":" + secs;
    }

    /**
     * Parses a DRMAA C {@code [[h:]m:]s} time limit string into seconds.
     */
    static long parseTimeLimit(String value) {
        String[] parts = value.split(":", -1);
        if (parts.length < 1 || parts.length > 3) {
            throw new InternalException("Time limit property is unparsable: " + value);
        }
        long[] factors;
        if (parts.length == 1) {
            factors = new long[] {1L};
        } else if (parts.length == 2) {
            factors = new long[] {60L, 1L};
        } else {
            factors = new long[] {3600L, 60L, 1L};
        }

        long total = 0L;
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            if (part.isEmpty()) {
                throw new InternalException("Time limit property is unparsable: " + value);
            }
            long component;
            try {
                component = Long.parseLong(part);
            } catch (NumberFormatException e) {
                InternalException failure =
                        new InternalException("Time limit property is unparsable: " + value);
                failure.initCause(e);
                throw failure;
            }
            if (component < 0L || component > Long.MAX_VALUE / factors[i]) {
                throw new InternalException("Time limit property is out of range: " + value);
            }
            long scaled = component * factors[i];
            if (total > Long.MAX_VALUE - scaled) {
                throw new InternalException("Time limit property is out of range: " + value);
            }
            total += scaled;
        }
        return total;
    }

    private static void checkPath(String path) {
        if (path == null) {
            return;
        }
        if (path.indexOf(HOME_DIRECTORY) > 0) {
            throw new IllegalArgumentException(
                    HOME_DIRECTORY + " may only appear at the beginning of the path.");
        }
        if (path.indexOf(WORKING_DIRECTORY) > 0) {
            throw new IllegalArgumentException(
                    WORKING_DIRECTORY + " may only appear at the beginning of the path.");
        }
    }
}
