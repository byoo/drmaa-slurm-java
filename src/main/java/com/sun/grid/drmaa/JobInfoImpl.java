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

import java.util.HashMap;
import java.util.Map;
import org.ggf.drmaa.JobInfo;

/**
 * Information about a completed job.
 *
 * <p>The native bridge packs the result of the DRMAA {@code drmaa_w*}
 * classification functions into {@code status}.  The layout is shared with
 * {@code native/drmaa_jni.c} and must be kept in sync:</p>
 *
 * <pre>
 * bit 0      job exited normally
 * bit 1      job was terminated by a signal
 * bit 2      core file was created
 * bit 3      job was aborted (never ran)
 * bits 4-11  exit status (0-255)
 * </pre>
 */
public class JobInfoImpl implements JobInfo {
    private static final int EXITED_BIT = 0x00000001;
    private static final int SIGNALED_BIT = 0x00000002;
    private static final int COREDUMP_BIT = 0x00000004;
    private static final int NEVERRAN_BIT = 0x00000008;
    private static final int EXIT_STATUS_BITS = 0x00000FF0;
    private static final int EXIT_STATUS_OFFSET = 4;

    private final String jobId;
    private final int status;
    private final String signal;
    private final Map<String, String> resources;

    /**
     * Called from the JNI bridge after {@code drmaa_wait()} returns.
     *
     * @param jobId the job identifier returned by the DRM
     * @param status packed job termination status
     * @param resourceUsage name=value resource usage entries, or null
     * @param signal terminating signal name, or null
     */
    JobInfoImpl(String jobId, int status, String[] resourceUsage, String signal) {
        this.jobId = jobId;
        this.status = status;
        this.resources = nameValuesToMap(resourceUsage);
        this.signal = signal;
    }

    @Override
    public int getExitStatus() {
        if (!hasExited()) {
            throw new IllegalStateException("Job did not exit normally");
        }
        return (status & EXIT_STATUS_BITS) >> EXIT_STATUS_OFFSET;
    }

    @Override
    public String getTerminatingSignal() {
        if (!hasSignaled()) {
            throw new IllegalStateException("Job was not terminated by a signal");
        }
        return signal;
    }

    @Override
    public boolean hasCoreDump() {
        return (status & COREDUMP_BIT) != 0;
    }

    @Override
    public boolean hasExited() {
        return (status & EXITED_BIT) != 0;
    }

    @Override
    public boolean hasSignaled() {
        return (status & SIGNALED_BIT) != 0;
    }

    @Override
    public boolean wasAborted() {
        return (status & NEVERRAN_BIT) != 0;
    }

    @Override
    public String getJobId() {
        return jobId;
    }

    @Override
    public Map getResourceUsage() {
        return resources;
    }

    private static Map<String, String> nameValuesToMap(String[] nameValuePairs) {
        if (nameValuePairs == null) {
            return null;
        }
        Map<String, String> map = new HashMap<String, String>();
        for (String pair : nameValuePairs) {
            if (pair == null) {
                continue;
            }
            int equals = pair.indexOf('=');
            if (equals < 0) {
                continue;
            }
            map.put(pair.substring(0, equals), pair.substring(equals + 1));
        }
        return map;
    }
}
