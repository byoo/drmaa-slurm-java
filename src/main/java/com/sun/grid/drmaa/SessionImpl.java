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

import java.util.Arrays;
import java.util.List;
import org.ggf.drmaa.DrmaaException;
import org.ggf.drmaa.InternalException;
import org.ggf.drmaa.InvalidJobTemplateException;
import org.ggf.drmaa.JobInfo;
import org.ggf.drmaa.JobTemplate;
import org.ggf.drmaa.Session;
import org.ggf.drmaa.Version;

/**
 * DRMAA version 1 session backed by the JNI bridge in {@code drmaa_jni}.
 *
 * <p>The bridge calls the standard DRMAA C version 1 API.  It can use
 * {@code libdrmaa} from slurm-drmaa or from SGE/Open Cluster Scheduler; the
 * library is loaded at runtime, so this class has no link-time dependency on
 * a particular scheduler.</p>
 */
public class SessionImpl implements Session {
    private static final String JNI_LIBRARY = "drmaa_jni";
    private static final String JNI_LIBRARY_PROPERTY = "drmaa.jni.library";
    private static final String JNI_LIBRARY_ENV = "DRMAA_JNI_LIBRARY";

    static {
        loadJniLibrary();
    }

    /**
     * Creates a new session object.  Call {@link #init(String)} before using
     * any operation that talks to the DRM.
     */
    SessionImpl() {
    }

    private static void loadJniLibrary() {
        String explicit = System.getProperty(JNI_LIBRARY_PROPERTY);
        if (explicit == null || explicit.trim().isEmpty()) {
            explicit = System.getenv(JNI_LIBRARY_ENV);
        }

        try {
            if (explicit != null && !explicit.trim().isEmpty()) {
                System.load(explicit.trim());
            } else {
                System.loadLibrary(JNI_LIBRARY);
            }
        } catch (UnsatisfiedLinkError e) {
            UnsatisfiedLinkError failure = new UnsatisfiedLinkError(
                    "Cannot load the DRMAA JNI bridge library '" + JNI_LIBRARY + "'. "
                    + "Add target/native to -Djava.library.path, or set -D"
                    + JNI_LIBRARY_PROPERTY + " or " + JNI_LIBRARY_ENV
                    + " to the full path of the JNI library. "
                    + "Original error: " + e.getMessage());
            failure.initCause(e);
            throw failure;
        }
    }

    @Override
    public void init(String contact) throws DrmaaException {
        nativeInit(contact);
    }

    @Override
    public void exit() throws DrmaaException {
        nativeExit();
    }

    @Override
    public JobTemplate createJobTemplate() throws DrmaaException {
        int id = nativeAllocateJobTemplate();
        return new JobTemplateImpl(this, id);
    }

    @Override
    public void deleteJobTemplate(JobTemplate jt) throws DrmaaException {
        JobTemplateImpl impl = requireJobTemplate(jt);
        synchronized (impl) {
            nativeDeleteJobTemplate(impl.getId());
        }
    }

    @Override
    public String runJob(JobTemplate jt) throws DrmaaException {
        JobTemplateImpl impl = requireJobTemplate(jt);
        synchronized (impl) {
            return nativeRunJob(impl.getId());
        }
    }

    @Override
    public List runBulkJobs(JobTemplate jt, int start, int end, int incr)
            throws DrmaaException {
        JobTemplateImpl impl = requireJobTemplate(jt);
        String[] jobIds;
        synchronized (impl) {
            jobIds = nativeRunBulkJobs(impl.getId(), start, end, incr);
        }
        return Arrays.asList(jobIds);
    }

    @Override
    public void control(String jobId, int action) throws DrmaaException {
        requireJobId(jobId);
        nativeControl(jobId, action);
    }

    @Override
    public void synchronize(List jobIds, long timeout, boolean dispose)
            throws DrmaaException {
        if (jobIds == null) {
            throw new NullPointerException("Job id list is null");
        }

        String[] ids = new String[jobIds.size()];
        int index = 0;
        for (Object value : jobIds) {
            if (value == null) {
                throw new NullPointerException("Job id at index " + index + " is null");
            }
            if (!(value instanceof String)) {
                throw new IllegalArgumentException(
                        "Job id at index " + index + " is not a String");
            }
            ids[index++] = (String) value;
        }

        if (ids.length == 0) {
            return;
        }
        nativeSynchronize(ids, timeout, dispose);
    }

    @Override
    public JobInfo wait(String jobId, long timeout) throws DrmaaException {
        requireJobId(jobId);
        return nativeWait(jobId, timeout);
    }

    @Override
    public int getJobProgramStatus(String jobId) throws DrmaaException {
        requireJobId(jobId);
        return nativeGetJobProgramStatus(jobId);
    }

    @Override
    public String getContact() {
        try {
            return nativeGetContact();
        } catch (DrmaaException e) {
            throw toInternalException(e);
        }
    }

    @Override
    public Version getVersion() {
        return new Version(1, 0);
    }

    @Override
    public String getDrmSystem() {
        try {
            return nativeGetDRMSInfo();
        } catch (DrmaaException e) {
            throw toInternalException(e);
        }
    }

    @Override
    public String getDrmaaImplementation() {
        try {
            return nativeGetDRMAAImplementation();
        } catch (DrmaaException e) {
            throw toInternalException(e);
        }
    }

    private JobTemplateImpl requireJobTemplate(JobTemplate jt)
            throws InvalidJobTemplateException {
        if (jt == null) {
            throw new NullPointerException("JobTemplate is null");
        }
        if (!(jt instanceof JobTemplateImpl)) {
            throw new InvalidJobTemplateException(
                    "JobTemplate was not created by this DRMAA implementation");
        }
        JobTemplateImpl impl = (JobTemplateImpl) jt;
        if (impl.getSession() != this) {
            throw new InvalidJobTemplateException(
                    "JobTemplate belongs to a different DRMAA session");
        }
        return impl;
    }

    private static void requireJobId(String jobId) {
        if (jobId == null) {
            throw new NullPointerException("Job id is null");
        }
    }

    private static InternalException toInternalException(DrmaaException e) {
        InternalException failure = new InternalException(
                e.getClass().getSimpleName() + ": " + e.getMessage());
        failure.initCause(e);
        return failure;
    }

    // ------------------------------------------------------------------
    // Native methods provided by libdrmaa_jni
    // ------------------------------------------------------------------

    private native void nativeInit(String contact) throws DrmaaException;

    private native void nativeExit() throws DrmaaException;

    private native String nativeGetContact() throws DrmaaException;

    private native String nativeGetDRMSInfo() throws DrmaaException;

    private native String nativeGetDRMAAImplementation() throws DrmaaException;

    native boolean nativeBlockEmailWorkaroundActive();

    private native int nativeGetJobProgramStatus(String jobId) throws DrmaaException;

    private native String[] nativeRunBulkJobs(int jtId, int start, int end, int incr)
            throws DrmaaException;

    private native String nativeRunJob(int jtId) throws DrmaaException;

    private native void nativeControl(String jobId, int action) throws DrmaaException;

    private native void nativeSynchronize(String[] jobIds, long timeout, boolean dispose)
            throws DrmaaException;

    private native JobInfoImpl nativeWait(String jobId, long timeout)
            throws DrmaaException;

    private native int nativeAllocateJobTemplate() throws DrmaaException;

    native void nativeSetAttributeValue(int jtId, String name, String value)
            throws DrmaaException;

    native void nativeSetAttributeValues(int jtId, String name, String[] values)
            throws DrmaaException;

    native String[] nativeGetAttributeNames(int jtId) throws DrmaaException;

    native String[] nativeGetAttribute(int jtId, String name) throws DrmaaException;

    native void nativeDeleteJobTemplate(int jtId) throws DrmaaException;
}
